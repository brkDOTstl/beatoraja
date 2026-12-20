package bms.player.beatoraja.audio;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * PortAudioDriver / GdxAudioDeviceDriver 共通のソフトウェアミキサー。
 * <p>
 * 各入力は {@link AudioBus} ごとのバッファに足し込まれ、最後に全バスを合算して出力する。
 * 処理順: KEY/BG 対象のFX → 全バス合算 → MASTER 対象のFX → MASTERイコライザー → 単一リミッター。
 * FX・EQがすべて無効かつ {@link #setAlwaysLimitOutput(boolean)} が false なら出力はバス合算そのまま(リミッターも通らない)。
 * {@link #setAlwaysLimitOutput(boolean)} が true の場合も最終出力段の単一 {@link OutputLimiter} のみが動作し、
 * {@link OutputLimiter#CEILING} 以下の信号はアイドル時にビット単位でそのまま通過する。
 * <p>
 * 入力の管理メソッドは任意のスレッドから呼べる。{@link #mix} はミキサースレッドからのみ呼ぶこと。
 */
final class AudioMixer {

	/**
	 * Pre-allocated per-bus scratch capacity (matches {@link WasapiConfig#MAX_BUFFER_FRAMES}
	 * and {@link bms.player.beatoraja.AudioConfig#DEVICE_BUFFER_SIZE_MAX}) so late WASAPI/PortAudio
	 * buffer refills never allocate {@code float[]} buffers on the real-time audio thread.
	 */
	static final int DEFAULT_INITIAL_BUFFER_FRAMES = 4096;

	private final Input[] inputs;
	// Exclusive upper bound of occupied slots, guarded by inputs. Holes retain their order.
	private int activeHighWater;
	/** 出力チャンネル数(1 or 2) */
	private final int channels;
	private final float[][] busBuffers = new float[AudioBus.VALUES.length][];
	private final int[] dirtyBusLength = new int[AudioBus.VALUES.length];
	private final Equalizer masterEqualizer;
	private final EffectSlot[] effectSlots = new EffectSlot[EffectSettings.SLOTS];
	private final OutputLimiter limiter;
	private volatile boolean alwaysLimitOutput = false;
	private volatile EffectSettings effects = EffectSettings.NONE;
	private long idcount;
	private boolean closed;

	AudioMixer(int sources, int channels) {
		this(sources, channels, DEFAULT_INITIAL_BUFFER_FRAMES);
	}

	AudioMixer(int sources, int channels, int initialBufferFrames) {
		if (channels != 1 && channels != 2) {
			throw new IllegalArgumentException("Unsupported channel count: " + channels);
		}
		this.channels = channels;
		masterEqualizer = new Equalizer(channels);
		for (int i = 0; i < effectSlots.length; i++) {
			effectSlots[i] = new EffectSlot(channels);
		}
		limiter = new OutputLimiter(channels);
		inputs = new Input[Math.max(sources, 0)];
		for (int i = 0; i < inputs.length; i++) {
			inputs[i] = new Input();
		}
		ensureBusCapacity(initialBufferFrames);
	}

	/**
	 * Ensures each bus scratch buffer can hold at least {@code frames} interleaved frames without
	 * allocating inside {@link #mix}. Callers should invoke this off the real-time thread during
	 * setup if they can render blocks larger than {@link #DEFAULT_INITIAL_BUFFER_FRAMES}.
	 */
	void ensureBusCapacity(int frames) {
		if (frames <= 0) {
			return;
		}
		final int length = Math.multiplyExact(frames, channels);
		for (int b = 0; b < busBuffers.length; b++) {
			float[] buf = busBuffers[b];
			if (buf == null || buf.length < length) {
				busBuffers[b] = new float[length];
				dirtyBusLength[b] = 0;
			}
		}
	}

	int getChannels() {
		return channels;
	}

	int getSources() {
		return inputs.length;
	}

	/**
	 * MASTERイコライザーの設定を差し替える。任意のスレッドから呼べる。
	 */
	void setMasterEqualizer(EqualizerSettings settings) {
		masterEqualizer.setSettings(settings);
	}

	EqualizerSettings getMasterEqualizer() {
		return masterEqualizer.getSettings();
	}

	/**
	 * FXスロットの設定を差し替える。任意のスレッドから呼べる。
	 */
	void setEffects(EffectSettings settings) {
		effects = settings != null ? settings : EffectSettings.NONE;
	}

	EffectSettings getEffects() {
		return effects;
	}

	/** テスト用 */
	EffectSlot getEffectSlot(int slot) {
		return effectSlots[slot];
	}

	/** テスト用 */
	OutputLimiter getLimiter() {
		return limiter;
	}

	/**
	 * 空いている入力に音源を割り当てる。
	 *
	 * @return 入力ID。空きがない場合、音源がnullの場合、クローズ済みの場合は-1
	 */
	long put(PCM pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) {
		if (pcm == null) {
			return -1;
		}
		synchronized (inputs) {
			if (closed) return -1;
			for (int i = 0; i < inputs.length; i++) {
				Input input = inputs[i];
				if (input.pos == -1) {
					activeHighWater = Math.max(activeHighWater, i + 1);
					input.pcm = pcm;
					input.volume = volume;
					input.pitch = pitch;
					input.loop = loop;
					input.id = idcount++;
					input.channel = channel;
					input.bus = bus != null ? bus : AudioBus.KEY;
					input.pos = 0;
					input.posf = 0;
					return input.id;
				}
			}
		}
		return -1;
	}

	/**
	 * 同一チャンネルの再生中入力を停止し、単一ロック内で先頭から再割り当てする。
	 * {@link #stop(PCM, int)} と {@link #put} を分離した場合に生じるブロック間の無音ギャップを防ぐ。
	 * <p>
	 * 非負チャンネル ({@code channel >= 0}、譜面のWAV/ピッチチャンネル) はバスを跨いで同一チャンネル上で
	 * 再生中の任意の {@link PCM} を単一ロック内で原子的に置換する（全スロット使用中を含む）。
	 * 負チャンネル ({@code channel < 0}、例: {@link AudioBus#SYSTEM} の {@code -1}) は
	 * {@code (pcm, channel)} 一致で扱うため、異なるシステム音は互いに分離される。
	 *
	 * @return 入力ID。空きがない場合、音源がnullの場合、クローズ済みの場合は-1
	 */
	long replace(PCM pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) {
		if (pcm == null) {
			return -1;
		}
		synchronized (inputs) {
			if (closed) return -1;
			int target = -1;
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.pos == -1) {
					if (target == -1) {
						target = i;
					}
				} else if (matchesChannel(input, pcm, channel)) {
					clearSlot(input);
					if (target == -1) {
						target = i;
					}
				}
			}
			if (target == -1 && activeHighWater < inputs.length) {
				target = activeHighWater;
			}
			if (target != -1) {
				Input input = inputs[target];
				activeHighWater = Math.max(activeHighWater, target + 1);
				input.pcm = pcm;
				input.volume = volume;
				input.pitch = pitch;
				input.loop = loop;
				input.id = idcount++;
				input.channel = channel;
				input.bus = bus != null ? bus : AudioBus.KEY;
				input.pos = 0;
				input.posf = 0;
				trimInactiveTail();
				return input.id;
			}
			trimInactiveTail();
		}
		return -1;
	}

	void setVolume(long id, float volume) {
		synchronized (inputs) {
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.id == id) {
					input.volume = volume;
					break;
				}
			}
		}
	}

	void setVolume(PCM pcm, int channel, float volume) {
		synchronized (inputs) {
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.pos != -1 && matchesChannel(input, pcm, channel)) {
					input.volume = volume;
				}
			}
		}
	}

	boolean isPlaying(PCM pcm) {
		synchronized (inputs) {
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.pcm == pcm) {
					return input.pos != -1;
				}
			}
		}
		return false;
	}

	void stop(PCM pcm) {
		synchronized (inputs) {
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.pcm == pcm) {
					clearSlot(input);
				}
			}
			trimInactiveTail();
		}
	}

	void stop(PCM pcm, int channel) {
		synchronized (inputs) {
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.pos != -1 && matchesChannel(input, pcm, channel)) {
					clearSlot(input);
				}
			}
			trimInactiveTail();
		}
	}

	/**
	 * 再生中の全入力を解放するが、ミキサー自体はクローズしない（WASAPI再接続時の無音リセット用）。
	 */
	void clearActiveInputs() {
		synchronized (inputs) {
			while (activeHighWater > 0) clearSlot(inputs[--activeHighWater]);
		}
	}

	/**
	 * 全入力を解放し、以後の {@link #put} を拒否する。
	 */
	void close() {
		synchronized (inputs) {
			closed = true;
			while (activeHighWater > 0) clearSlot(inputs[--activeHighWater]);
		}
	}

	private void trimInactiveTail() {
		while (activeHighWater > 0 && inputs[activeHighWater - 1].pos == -1) activeHighWater--;
	}

	private static boolean matchesChannel(Input input, PCM pcm, int channel) {
		return input.channel == channel && (channel >= 0 || input.pcm == pcm);
	}

	private static void clearSlot(Input input) {
		input.pcm = null;
		input.pos = -1;
		input.posf = 0;
		input.loop = false;
		input.id = Long.MIN_VALUE;
		input.channel = -1;
	}

	/**
	 * 1バッファ分をミックスする。
	 *
	 * @param out インターリーブ出力。frames * channels 以上の長さ
	 * @param frames フレーム数
	 * @param globalPitch 全体ピッチ
	 */
	void mix(float[] out, int frames, float globalPitch) {
		mix(out, frames, globalPitch, 0);
	}

	/**
	 * 1バッファ分をミックスし、MASTERエフェクトをかける。
	 *
	 * @param sampleRate 出力サンプルレート。0以下ならエフェクトをかけない
	 */
	void mix(float[] out, int frames, float globalPitch, int sampleRate) {
		final int length = frames * channels;
		for (int b = 0; b < busBuffers.length; b++) {
			float[] buf = busBuffers[b];
			if (buf == null || buf.length < length) {
				busBuffers[b] = new float[length];
			} else if (dirtyBusLength[b] != 0) {
				// Clear the entire previous extent even if this block is shorter.
				Arrays.fill(buf, 0, dirtyBusLength[b], 0f);
			}
			dirtyBusLength[b] = 0;
		}

		synchronized (inputs) {
			for (int i = 0; i < activeHighWater; i++) {
				Input input = inputs[i];
				if (input.pos != -1) {
					int bus = input.bus.ordinal();
					dirtyBusLength[bus] = length;
					mixInput(input, busBuffers[bus], frames, globalPitch);
				}
			}
			trimInactiveTail();
		}

		boolean processed = false;
		if (sampleRate > 0) {
			final EffectSettings fx = effects;
			for (int i = 0; i < effectSlots.length; i++) {
				effectSlots[i].update(fx, i, sampleRate);
			}
			for (EffectSlot slot : effectSlots) {
				if (slot.isRunning() && slot.getTarget() != EffectTarget.MASTER) {
					int bus = busOf(slot.getTarget()).ordinal();
					dirtyBusLength[bus] = length;
					slot.process(busBuffers[bus], frames);
					processed = true;
				}
			}
		}

		sumBuses(out, length, processed);
		if (sampleRate <= 0) {
			return;
		}
		for (EffectSlot slot : effectSlots) {
			if (slot.isRunning() && slot.getTarget() == EffectTarget.MASTER) {
				slot.process(out, frames);
				processed = true;
			}
		}
		processed |= masterEqualizer.process(out, frames, sampleRate);
		if (processed || alwaysLimitOutput || !limiter.isIdle()) {
			limiter.process(out, frames, sampleRate);
		}
	}

	/**
	 * FX・EQが無効な場合でも最終出力段で単一の {@link OutputLimiter} を常時有効にするか設定する。
	 * デフォルトは false (素の {@link AudioMixer} 利用時との完全互換)。
	 */
	public void setAlwaysLimitOutput(boolean enabled) {
		this.alwaysLimitOutput = enabled;
	}

	boolean isAlwaysLimitOutput() {
		return alwaysLimitOutput;
	}

	OutputLimiter getOutputLimiter() {
		return limiter;
	}

	void resetOutputLimiter() {
		limiter.reset();
	}

	private static AudioBus busOf(EffectTarget target) {
		return target == EffectTarget.BGM ? AudioBus.BG : AudioBus.KEY;
	}

	/** Preserve SYSTEM + KEY + BG order. Bus effects can emit a tail or signed
	 * zero without a live input, so always use the original sum when they run. */
	private void sumBuses(float[] out, int length, boolean busEffect) {
		int system = AudioBus.SYSTEM.ordinal(), key = AudioBus.KEY.ordinal(), bg = AudioBus.BG.ordinal();
		if (!busEffect) {
			// Skip clean buses without reordering any of the additions.
			if (dirtyBusLength[system] == 0) {
				sumPair(out, length, key, bg);
				return;
			}
			if (dirtyBusLength[key] == 0 || dirtyBusLength[bg] == 0) {
				sumPair(out, length, system, dirtyBusLength[key] == 0 ? bg : key);
				return;
			}
		}
		float[] s = busBuffers[system], k = busBuffers[key], b = busBuffers[bg];
		for (int i = 0; i < length; i++) out[i] = s[i] + k[i] + b[i];
	}

	private void sumPair(float[] out, int length, int first, int second) {
		boolean a = dirtyBusLength[first] != 0, b = dirtyBusLength[second] != 0;
		if (!a && !b) {
			Arrays.fill(out, 0, length, 0f);
		} else if (!a || !b) {
			System.arraycopy(busBuffers[a ? first : second], 0, out, 0, length);
		} else {
			float[] left = busBuffers[first], right = busBuffers[second];
			for (int i = 0; i < length; i++) out[i] = left[i] + right[i];
		}
	}

	private void mixInput(Input input, float[] dst, int frames, float globalPitch) {
		final PCM<?> pcm = input.pcm;
		final int srcChannels = pcm.channels;
		final float step = globalPitch * input.pitch;
		int pos = input.pos;

		// A previous pitch change can leave a fractional phase even after returning to 1x.
		if (step == 1f && input.posf == 0f && srcChannels > 0 && pcm.len - pos >= srcChannels) {
			int written = 0;
			while (written < frames) {
				int chunk = Math.min(frames - written, (pcm.len - pos) / srcChannels);
				addRun(pcm, pcm.start + pos, dst, written * channels, chunk, input.volume);
				written += chunk;
				pos += chunk * srcChannels;
				if (pcm.len - pos < srcChannels) {
					if (!input.loop) {
						clearSlot(input);
						return;
					}
					pos = 0;
				}
			}
			input.pos = pos;
			return;
		}

		mixPitched(input, dst, frames, step);
	}

	// Matching layouts copy interleaved samples in one pass. A mono destination
	// takes the left channel; a mono source feeds both destination channels.
	private void addRun(PCM<?> pcm, int start, float[] dst, int offset, int frames, float volume) {
		boolean same = pcm.channels == channels;
		int stride = same ? 1 : pcm.channels;
		int passes = same ? 1 : channels;
		int end = offset + frames * channels;
		for (int channel = 0; channel < passes; channel++) {
			int src = start + (pcm.channels > 1 ? channel : 0);
			int first = offset + channel;
			if (pcm instanceof ShortDirectPCM direct) {
				ByteBuffer data = direct.sample;
				for (int i = first; i < end; i += passes, src += stride)
					dst[i] += (float) data.getShort(src * 2) * volume / Short.MAX_VALUE;
			} else if (pcm instanceof ShortPCM shorts) {
				short[] data = shorts.sample;
				for (int i = first; i < end; i += passes, src += stride)
					dst[i] += (float) data[src] * volume / Short.MAX_VALUE;
			} else if (pcm instanceof FloatPCM floats) {
				float[] data = floats.sample;
				for (int i = first; i < end; i += passes, src += stride)
					dst[i] += data[src] * volume;
			} else if (pcm instanceof BytePCM bytes) {
				byte[] data = bytes.sample;
				for (int i = first; i < end; i += passes, src += stride)
					dst[i] += (float) data[src] * volume / 128f;
			}
		}
	}

	// Dispatch once per voice. A shared per-sample reader lost JIT inlining on mixed PCM.
	private void mixPitched(Input input, float[] dst, int frames, float step) {
		final PCM<?> pcm = input.pcm;
		final int start = pcm.start;
		final int length = frames * channels;
		final boolean stereo = channels == 2;
		final int right = pcm.channels > 1 ? 1 : 0;
		final float volume = input.volume;
		// Two non-negative floats below one cannot reach two, even after rounding.
		final boolean subunit = step >= 0f && step < 1f && input.posf >= 0f && input.posf < 1f;
		if (pcm instanceof ShortDirectPCM p) {
			ByteBuffer data = p.sample;
			for (int i = 0; i < length; i += channels) {
				int index = start + input.pos;
				dst[i] += (float) data.getShort(index * 2) * volume / Short.MAX_VALUE;
				if (stereo) dst[i + 1] += (float) data.getShort((index + right) * 2) * volume / Short.MAX_VALUE;
				if (!advance(input, step, subunit)) return;
			}
		} else if (pcm instanceof ShortPCM p) {
			short[] data = p.sample;
			for (int i = 0; i < length; i += channels) {
				int index = start + input.pos;
				dst[i] += (float) data[index] * volume / Short.MAX_VALUE;
				if (stereo) dst[i + 1] += (float) data[index + right] * volume / Short.MAX_VALUE;
				if (!advance(input, step, subunit)) return;
			}
		} else if (pcm instanceof FloatPCM p) {
			float[] data = p.sample;
			for (int i = 0; i < length; i += channels) {
				int index = start + input.pos;
				dst[i] += data[index] * volume;
				if (stereo) dst[i + 1] += data[index + right] * volume;
				if (!advance(input, step, subunit)) return;
			}
		} else if (pcm instanceof BytePCM p) {
			byte[] data = p.sample;
			for (int i = 0; i < length; i += channels) {
				int index = start + input.pos;
				dst[i] += (float) data[index] * volume / 128f;
				if (stereo) dst[i + 1] += (float) data[index + right] * volume / 128f;
				if (!advance(input, step, subunit)) return;
			}
		} else {
			for (int f = 0; f < frames; f++) {
				if (!advance(input, step, subunit)) return;
			}
		}
	}

	private static boolean advance(Input input, float step, boolean subunit) {
		int stride = input.pcm.channels;
		float phase = input.posf + step;
		int inc = subunit ? (phase >= 1f ? 1 : 0) : (int) phase;
		if (inc > 0) {
			input.pos += stride * inc;
			phase -= (float) inc;
		}
		input.posf = phase;
		if (input.pos + stride - 1 < input.pcm.len) return true;
		if (input.loop) {
			input.pos = 0;
			return true;
		}
		clearSlot(input);
		return false;
	}

	private static final class Input {
		PCM pcm;
		float volume;
		float pitch;
		int pos = -1;
		float posf;
		boolean loop;
		long id = Long.MIN_VALUE;
		int channel = -1;
		AudioBus bus = AudioBus.KEY;
	}
}
