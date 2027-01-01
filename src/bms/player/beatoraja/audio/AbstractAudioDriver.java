package bms.player.beatoraja.audio;

import bms.model.*;
import bms.player.beatoraja.JfrFrameDiagnostics;
import bms.player.beatoraja.ResourcePool;
import bms.player.beatoraja.audio.TimeStretchProcessor;
import bms.player.beatoraja.song.ResourceResolver;
import bms.player.beatoraja.song.SongResource;
import bms.player.beatoraja.song.SongResources;
import bms.player.beatoraja.song.archive.SongArchives;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.badlogic.gdx.utils.*;

/**
 * 抽象オーディオドライバー
 * 
 * @author exch
 *
 * @param <T>
 *            音源データ
 */
public abstract class AbstractAudioDriver<T> implements AudioDriver {

	/**
	 * 効果音マップ
	 */
	private ObjectMap<String, AudioElement<T>> soundmap = new ObjectMap<String, AudioElement<T>>();
	/**
	 * キー音マップ(音切りなし)
	 */
	private T[] wavmap = (T[]) new Object[0];
	/**
	 * キー音マップ(音切りあり)
	 */
	private SliceWav<T>[][] slicesound = new SliceWav[0][0];
	
	private T[][] additionalKeySounds = (T[][]) new Object[6][2];
	private final java.util.concurrent.ConcurrentHashMap<Integer, T> resumedVoices = new java.util.concurrent.ConcurrentHashMap<>();
	/**
	 * キー音読み込み進捗状況
	 */
	private AtomicInteger progress = new AtomicInteger();
	/**
	 * NoteMap Size
	 */
	private int noteMapSize = 0;
	/**
	 * キー音ボリューム
	 */
	private float volume = 1.0f;
	/**
	 * 音源全体のピッチ
	 */
	private float globalPitch = 1.0f;
	/**
	 * オフラインタイムストレッチ倍率(1.0で無効)
	 */
	private float timeStretchRate = 1.0f;
	/**
	 * オーディオキャッシュデータ
	 */
	private final AudioCache cache;
	private final AtomicBoolean preloadGcNeeded = new AtomicBoolean();
	private final Object releasedDirectLock = new Object();
	private final java.util.Set<IdentityBufferRef> releasedDirectRefs = new java.util.HashSet<>();
	private final ReferenceQueue<ByteBuffer> releasedDirectQueue = new ReferenceQueue<>();
	private final AtomicLong evictedEntryCount = new AtomicLong();
	private SongResource modelResource;
	
	private int sampleRate;
	int channels;

	public AbstractAudioDriver(int maxgen) {
		cache = new AudioCache(Math.max(maxgen, 1));
	}
	/**
	 * パスで指定された効果音ファイルの音源データを取得する
	 * 
	 * @param p
	 *            音源データのパス
	 * @return 音源データ
	 */
	protected abstract T getKeySound(Path p);

	/** Allows archive and remote resources to bypass file-system materialization. */
	protected T getKeySound(SongResource resource) {
		try {
			return getKeySound(resource.materialize());
		} catch (Exception e) {
			Logger.getGlobal().warning("音源読み込み失敗。" + e.getMessage());
			return null;
		}
	}

	/**
	 * PCMオブジェクトで指定されたキー音の音源データを取得する
	 * 
	 * @param pcm
	 * @return
	 */
	protected abstract T getKeySound(PCM pcm);

	/**
	 * 音源データを開放する
	 * 
	 * @param pcm
	 *            開放する音源データ
	 */
	protected abstract void disposeKeySound(T pcm);

	/**
	 * キー音を再生する
	 * 
	 * @param wav
	 *            音源データ
	 * @param channel
	 *            チャンネル番号(0-)
	 * @param volume
	 *            ボリューム(0.0-1.0)
	 * @param pitch
	 *            ピッチ(0.5 - 2.0)
	 * @param bus
	 *            送り先のバス
	 */
	protected abstract void play(T wav, int channel, float volume, float pitch, AudioBus bus);

	/**
	 * 同一チャンネルで再生中の同一音源を停止し、直ちに先頭から再生する。
	 * ソフトウェアミキサーを持つドライバは単一ロック内で原子的に差し替えるためにオーバーライドできる。
	 */
	protected void playReplacing(T wav, int channel, float volume, float pitch, AudioBus bus) {
		stop(wav, channel);
		play(wav, channel, volume, pitch, bus);
	}

	/**
	 * 効果音を再生する
	 * 
	 * @param id
	 *            音源データ
	 * @param volume
	 *            ボリューム(0.0-1.0)
	 * @param loop
	 *            ループ再生するかどうか
	 */
	protected abstract void play(AudioElement<T> id, float volume, boolean loop);

	/**
	 * 効果音を単音で再生する（同一音源が再生中なら停止して先頭から再生する）。
	 * ソフトウェアミキサーを持つドライバは単一ロック内で原子的に差し替えるためにオーバーライドできる。
	 */
	protected void playMonophonic(AudioElement<T> id, float volume, boolean loop) {
		if (id == null || id.audio == null) {
			return;
		}
		stop(id.audio);
		play(id, volume, loop);
	}
	
	/**
	 * 効果音のボリュームを設定する。再生中も可能
	 * 
	 * @param id
	 *            音源データ
	 * @param volume
	 *            ボリューム(0.0-1.0)
	 */
	protected abstract void setVolume(AudioElement<T> id, float volume);

	/**
	 * 音源データが再生されていれば停止する
	 * 
	 * @param id
	 *            音源データ
	 */
	protected abstract boolean isPlaying(T id);

	/**
	 * 音源データが再生されていれば停止する
	 * 
	 * @param id
	 *            音源データ
	 */
	protected abstract void stop(T id);

	/**
	 * 音源データが再生されていれば停止する
	 *
	 * @param id
	 *            音源データ
	 * @param channel
	 *            チャンネル番号(0-)
	 */
	protected abstract void stop(T id, int channel);

	/**
	 * 音源データが再生されていればボリュームを設定する。
	 *
	 * @param id
	 *            音源データ
	 * @param channel
	 *            チャンネル番号(0-)
	 * @param volume
	 *            ボリューム(0.0-1.0)
	 */
	protected abstract void setVolume(T id, int channel, float volume);

	public void play(String p, float volume, boolean loop) {
		final AudioElement<T> sound = getSound(p);
		if (sound != null) {
			play(sound, volume, loop);
		}
	}

	@Override
	public void play(SongResource resource, float volume, boolean loop) {
		final AudioElement<T> sound = getSound(resource);
		if (sound != null) {
			play(sound, volume, loop);
		}
	}

	@Override
	public void playMonophonic(String p, float volume, boolean loop) {
		final AudioElement<T> sound = getSound(p);
		if (sound != null) {
			playMonophonic(sound, volume, loop);
		}
	}
	
	private AudioElement<T> getSound(String p) {
		if (p == null || p.length() == 0) {
			return null;
		}
		AudioElement<T> sound = soundmap.get(p);
		if (!soundmap.containsKey(p)) {
			try {
				sound = new AudioElement(getKeySound(Paths.get(p)));
				sound = sound.audio != null ? sound : null;
				soundmap.put(p, sound);
			} catch (Exception e) {
				Logger.getGlobal().warning("音源読み込み失敗。" + e.getMessage());
			}
		}		
		return sound;
	}

	private AudioElement<T> getSound(SongResource resource) {
		if (resource == null) {
			return null;
		}
		String key = resource.cacheKey();
		AudioElement<T> sound = soundmap.get(key);
		if (!soundmap.containsKey(key)) {
			try {
				sound = new AudioElement<>(getKeySound(resource));
				sound = sound.audio != null ? sound : null;
				soundmap.put(key, sound);
			} catch (Exception e) {
				Logger.getGlobal().warning("音源読み込み失敗。" + e.getMessage());
			}
		}
		return sound;
	}

	public void setVolume(String p, float volume) {
		if (p == null || p.length() == 0) {
			return;
		}
		AudioElement<T> sound = soundmap.get(p);
		if (sound != null) {
			setVolume(sound, volume);
		}
	}

	@Override
	public void setVolume(SongResource resource, float volume) {
		if (resource == null) {
			return;
		}
		AudioElement<T> sound = soundmap.get(resource.cacheKey());
		if (sound != null) {
			setVolume(sound, volume);
		}
	}

	public boolean isPlaying(String p) {
		if (p == null || p.length() == 0) {
			return false;
		}
		AudioElement<T> sound = soundmap.get(p);
		if (sound != null) {
			return isPlaying(sound.audio);
		}
		return false;
	}

	@Override
	public boolean isPlaying(SongResource resource) {
		if (resource == null) {
			return false;
		}
		AudioElement<T> sound = soundmap.get(resource.cacheKey());
		return sound != null && isPlaying(sound.audio);
	}

	public int getSampleRate() {
		return sampleRate;
	}
	
	protected void setSampleRate(int sampleRate) {
		this.sampleRate = sampleRate;
	}
	
	public void stop(String p) {
		if (p == null || p.length() == 0) {
			return;
		}
		AudioElement<T> sound = soundmap.get(p);
		if (sound != null) {
			stop(sound.audio);
		}
	}

	@Override
	public void stop(SongResource resource) {
		if (resource == null) {
			return;
		}
		AudioElement<T> sound = soundmap.get(resource.cacheKey());
		if (sound != null) {
			stop(sound.audio);
		}
	}

	public void dispose(String p) {
		if (p == null || p.length() == 0) {
			return;
		}
		AudioElement<T> sound = soundmap.get(p);
		if (sound != null) {
			soundmap.remove(p);
			disposeKeySound(sound.audio);
		}
	}

	@Override
	public void dispose(SongResource resource) {
		if (resource == null) {
			return;
		}
		AudioElement<T> sound = soundmap.remove(resource.cacheKey());
		if (sound != null) {
			disposeKeySound(sound.audio);
		}
	}

	/**
	 * BMSの音源データを読み込む
	 *
	 * @param model BMSモデル
	 * @param stretchRate タイムストレッチ倍率(0.5 - 2.0, 1.0で無効)
	 */
	public synchronized void setModel(BMSModel model, float stretchRate) {
		SongResource resource = modelResource != null ? modelResource : SongResources.fromPath(Paths.get(model.getPath()));
		setModel(model, resource, stretchRate);
	}

	@Override
	public synchronized void setModel(BMSModel model, SongResource resource) {
		setModel(model, resource, 1f);
	}

	private void setModel(BMSModel model, SongResource resource, float stretchRate) {
		modelResource = resource;
		stop((Note) null);
		this.timeStretchRate = stretchRate > 0f ? stretchRate : 1f;
		Logger.getGlobal().info("音源ファイル読み込み開始。");
		String[] wavlist = model.getWavList();
		final int wavcount = wavlist.length;
		boolean use_defaultsound = false;
		Array<SliceWav<T>>[] slicesound;

		progress = new AtomicInteger();
		noteMapSize = 0;
		// BMS格納ディレクトリ
		SongResource directory = resource.parent();
		var lookup = ResourceResolver.Lookup.of(directory);

		if (model.getVolwav() > 0 && model.getVolwav() < 200) {
			volume = model.getVolwav() / 100f;
		} else {
			volume = 1.0f;
		}

		IntMap<List<Note>> notemap = new IntMap<List<Note>>();
		final int lanes = model.getMode().key;
		for (TimeLine tl : model.getAllTimeLines()) {
			for (int i = 0; i < lanes; i++) {
				final Note n = tl.getNote(i);
				if (n != null) {
					// 地雷ノートに音が定義されていない場合のみ、本体側で音の定義を追加
					if (!use_defaultsound && n instanceof MineNote && n.getWav() == wavcount) {
						use_defaultsound = true;
					}
					addNoteList(notemap, n);
					for (Note ln : n.getLayeredNotes()) {
						addNoteList(notemap, ln);
					}
				}
				if (tl.getHiddenNote(i) != null) {
					addNoteList(notemap, tl.getHiddenNote(i));
				}
			}
			for (Note n : tl.getBackGroundNotes()) {
				addNoteList(notemap, n);
			}
		}
		if (use_defaultsound) {
			wavmap = (T[]) new Object[wavcount+1];
			this.slicesound = new SliceWav[wavcount+1][];
			slicesound = new Array[wavcount+1];
		} else {
			wavmap = (T[]) new Object[wavcount];
			this.slicesound = new SliceWav[wavcount][];
			slicesound = new Array[wavcount];
		}
		noteMapSize = notemap.size;
		Map<Integer, List<Note>> map = new HashMap<>();
		notemap.iterator().forEachRemaining(m -> map.put(m.key, m.value));
		final long loadsBefore = cache.getLoadAttempts();
		final long directBefore = JfrFrameDiagnostics.isEnabled() ? JfrFrameDiagnostics.directBufferMemoryUsed() : 0L;
		final Object jfrPreload = JfrFrameDiagnostics.beginPreloadAsset("audio_set_model");
		final OggVorbisDecoder.DecodeStats oggBefore = OggVorbisDecoder.snapshotStats();
		final AtomicInteger cacheGets = new AtomicInteger();
		final AtomicInteger sliceGets = new AtomicInteger();
		final AtomicInteger registeredFull = new AtomicInteger();
		final AtomicInteger registeredSlices = new AtomicInteger();
		int evictedForJfr = 0;
		try (SongArchives.Lease ignoredLease = SongArchives.openLease(directory)) {
			map.entrySet().parallelStream().forEach(waventry -> {
				final int wavid = waventry.getKey();
				if (progress.get() >= noteMapSize) {
					return;
				}
				if (wavid < 0) {
					return;
				}
				try {
					String resolved = wavid < wavcount ? ResourceResolver.resolveSound(wavlist[wavid], lookup) : null;
					SongResource soundResource = wavid < wavcount ? directory.resolve(resolved != null ? resolved : wavlist[wavid])
							: SongResources.local(Paths.get("defaultsound/landmine.wav").toAbsolutePath());
					for (Note note : waventry.getValue()) {
						// 音切りあり・なし両方のデータが必要になるケースがある
						if (note.getMicroStarttime() == 0 && note.getMicroDuration() == 0) {
							// 音切りなしのケース
							cacheGets.incrementAndGet();
							wavmap[wavid] = cache.get(new AudioKey(soundResource, note, timeStretchRate));
							if (wavmap[wavid] == null) {
								break;
							}
							registeredFull.incrementAndGet();
						} else {
							// 音切りありのケース
							boolean b = true;
							if (slicesound[note.getWav()] == null) {
								slicesound[note.getWav()] = new Array<SliceWav<T>>();
							}
							for (SliceWav<T> slice : slicesound[note.getWav()]) {
								if (slice.starttime == note.getMicroStarttime() && slice.duration == note.getMicroDuration()) {
									b = false;
									break;
								}
							}
							if (b) {
								cacheGets.incrementAndGet();
								sliceGets.incrementAndGet();
								T sliceaudio = cache.get(new AudioKey(soundResource, note, timeStretchRate));
								if (sliceaudio != null) {
									slicesound[note.getWav()].add(new SliceWav<T>(note, sliceaudio));
									registeredSlices.incrementAndGet();
								}
							}
						}
					}
				} catch (java.io.IOException | RuntimeException e) {
					// 1 つの壊れた音源で、残りの音源の読み込みまで止めない。 / One broken file must not stop the others.
					Logger.getGlobal().warning("音源の読み込みに失敗しました - wav : " + wavid + " : " + e);
				}
				progress.incrementAndGet();
			});

			final long cacheLoads = cache.getLoadAttempts() - loadsBefore;
			final long cacheHits = Math.max(0L, cacheGets.get() - cacheLoads);
			final OggVorbisDecoder.DecodeStats oggAfter = OggVorbisDecoder.snapshotStats();
			Logger.getGlobal().info("音源ファイル読み込み完了。音源数:" + wavmap.length
					+ " (cacheGets=" + cacheGets.get()
					+ ", cacheHits=" + cacheHits
					+ ", cacheLoads=" + cacheLoads
					+ ", sliceGets=" + sliceGets.get()
					+ ", registeredFull=" + registeredFull.get()
					+ ", registeredSlices=" + registeredSlices.get()
					+ ", oggDecoder=" + (OggVorbisDecoder.isNativeDecoderEnabled() ? "stb" : "jorbis")
					+ ", oggNative=" + (oggAfter.nativeSuccess - oggBefore.nativeSuccess)
					+ ", oggFallback=" + (oggAfter.jorbisFallback - oggBefore.jorbisFallback)
					+ ", oggIrregular=" + (oggAfter.irregularFallback - oggBefore.irregularFallback)
					+ ", oggNativeErr=" + (oggAfter.nativeErrorFallback - oggBefore.nativeErrorFallback) + ")");
			for (int i = 0; i < wavmap.length; i++) {
				this.slicesound[i] = slicesound[i] != null ? slicesound[i].toArray(SliceWav.class) : new SliceWav[0];
			}

			final int prevsize = cache.size();
			cache.disposeOld();
			final int evicted = Math.max(0, prevsize - cache.size());
			evictedForJfr = evicted;
			if (evicted > 0) {
				preloadGcNeeded.set(true);
			}
			Logger.getGlobal().info("AudioCache容量 : " + cache.size() + " 開放 : " + (prevsize - cache.size()));

			progress.set(noteMapSize);
		} finally {
			if (jfrPreload != null) {
				JfrFrameDiagnostics.commitPreloadAsset(jfrPreload, (int) Math.max(0L, cache.getLoadAttempts() - loadsBefore),
						evictedForJfr, directBefore, JfrFrameDiagnostics.directBufferMemoryUsed());
			}
		}
	}
	
	public void setAdditionalKeySound(int judge, boolean fast, String p) {
		if(judge < 0 || judge >= additionalKeySounds.length) {
			return;
		}
		
		final AudioElement<T> sound = getSound(p);
		additionalKeySounds[judge][fast ? 0 : 1] = sound != null ? sound.audio : null;		
	}

	private void addNoteList(IntMap<List<Note>> notemap, Note n) {
		if (n.getWav() < 0) {
			return;
		}
		List<Note> notes = notemap.get(n.getWav());
		if (notes == null) {
			notes = new ArrayList<Note>();
			notemap.put(n.getWav(), notes);
		}

		for (Note note : notes) {
			if (n.getMicroStarttime() == note.getMicroStarttime() && n.getMicroDuration() == note.getMicroDuration()) {
				return;
			}
		}
		notes.add(n);
	}

	public void abort() {
		progress.set(noteMapSize);
	}

	public void play(Note n, float volume, int pitch) {
		play(n, volume, pitch, AudioBus.KEY);
	}

	@Override
	public void play(Note n, float volume, int pitch, AudioBus bus) {
		play0(n, this.volume * volume, pitch, bus);
		for (Note ln : n.getLayeredNotes()) {
			play0(ln, this.volume * volume, pitch, bus);
		}
	}

	public void play(int judge, boolean fast) {
		if(judge < 0 || judge >= additionalKeySounds.length) {
			return;
		}

		final T sound = additionalKeySounds[judge][fast ? 0 : 1];
		if (sound != null) {
			final int channel = (65536 + judge) * 256;
			playReplacing(sound, channel, volume, 1.0f, AudioBus.KEY);
		}

	}
	
	private int channel(int id, int pitch) {
		return id * 256 + pitch + 128;
	}

	private T resolveNoteAudio(Note n) {
		if (n == null) {
			return null;
		}
		final int id = n.getWav();
		if (id < 0 || id >= wavmap.length) {
			return null;
		}
		final long starttime = n.getMicroStarttime();
		final long duration = n.getMicroDuration();
		if (starttime == 0 && duration == 0) {
			return wavmap[id];
		}
		if (id >= slicesound.length || slicesound[id] == null) {
			return null;
		}
		for (SliceWav<T> slice : slicesound[id]) {
			if (slice != null && slice.starttime == starttime && slice.duration == duration) {
				return slice.wav;
			}
		}
		return null;
	}

	@Override
	public long getNoteDurationMicros(Note n) {
		final T asset = resolveNoteAudio(n);
		if (!(asset instanceof PCM<?> pcm)) {
			return 0L;
		}
		if (pcm.channels <= 0 || pcm.sampleRate <= 0 || pcm.len <= 0) {
			return 0L;
		}
		final long pcmDurationUs = ((long) (pcm.len / pcm.channels) * 1_000_000L) / pcm.sampleRate;
		if (pcmDurationUs <= 0L) {
			return 0L;
		}
		final long noteDurationUs = n.getMicroDuration();
		if (noteDurationUs > 0L) {
			final float stretch = getTimeStretchRate();
			final long logicalDurationUs = (Float.isFinite(stretch) && stretch > 0f && stretch != 1f)
					? Math.round(noteDurationUs / (double) stretch)
					: noteDurationUs;
			if (logicalDurationUs > 0L && logicalDurationUs < pcmDurationUs) {
				return logicalDurationUs;
			}
		}
		return pcmDurationUs;
	}

	@Override
	@SuppressWarnings("unchecked")
	public boolean playResumed(Note n, float volume, int pitchShift, AudioBus bus, long elapsedMicros) {
		try {
			final T asset = resolveNoteAudio(n);
			if (!(asset instanceof PCM<?> pcm)) {
				return false;
			}
			final int id = n.getWav();
			final int channel = channel(id, pitchShift);
			final float pitch = pitchShift != 0 ? (float) Math.pow(2.0, pitchShift / 12.0) : 1.0f;
			final float effectiveVolume = this.volume * volume;
			final AudioBus effectiveBus = bus != null ? bus : AudioBus.KEY;
			if (elapsedMicros <= 0L) {
				if (!resumedVoices.isEmpty()) {
					resumedVoices.remove(channel);
				}
				playReplacing(asset, channel, effectiveVolume, pitch, effectiveBus);
				return true;
			}
			final long durationUs = getNoteDurationMicros(n);
			if (durationUs <= 0L || elapsedMicros >= durationUs) {
				return false;
			}
			final PCM<?> tail = pcm.slice(elapsedMicros, 0L);
			if (tail == null) {
				return false;
			}
			final T tailAsset = (T) tail;
			playReplacing(tailAsset, channel, effectiveVolume, pitch, effectiveBus);
			resumedVoices.put(channel, tailAsset);
			return true;
		} catch (Exception e) {
			Logger.getGlobal().log(Level.WARNING, "Failed to resume note audio: " + n.getWav(), e);
			return false;
		}
	}

	private final void play0(Note n, float volume, int pitchShift, AudioBus bus) {
		try {
			final int id = n.getWav();
			if (id < 0) {
				return;
			}
			final int channel = channel(id, pitchShift);
			final float pitch = pitchShift != 0 ? (float)Math.pow(2.0, pitchShift / 12.0) : 1.0f;
			final long starttime = n.getMicroStarttime();
			final long duration = n.getMicroDuration();
			if (starttime == 0 && duration == 0) {
				final T wav = (T) wavmap[id];
				if (wav != null) {
					if (!resumedVoices.isEmpty()) {
						resumedVoices.remove(channel);
					}
					playReplacing(wav, channel, volume, pitch, bus);
				}
			} else {
				for (SliceWav<T> slice : slicesound[id]) {
					if (slice.starttime == starttime && slice.duration == duration) {
						if (!resumedVoices.isEmpty()) {
							resumedVoices.remove(channel);
						}
						playReplacing(slice.wav, channel, volume, pitch, bus);
						// System.out.println("slice WAV play - ID:" + id +
						// " start:" + starttime + " duration:" + duration);
						break;
					}
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	public void stop(Note n) {
		try {
			if (n == null) {
				for (T s : wavmap) {
					if (s != null) {
						stop(s);
					}
				}
				for (SliceWav<T>[] slices : slicesound) {
					for (SliceWav<T> slice : slices) {
						stop(slice.wav);
					}
				}
				if (!resumedVoices.isEmpty()) {
					for (Map.Entry<Integer, T> entry : new ArrayList<>(resumedVoices.entrySet())) {
						resumedVoices.remove(entry.getKey(), entry.getValue());
						stop(entry.getValue(), entry.getKey());
					}
				}
			} else {
				stop0(n);
				for (Note ln : n.getLayeredNotes()) {
					stop0(ln);
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	private final void stop0(Note n) {
		final int id = n.getWav();
		final int channel = channel(id, 0);
		if (id < 0) {
			return;
		}
		final long starttime = n.getMicroStarttime();
		final long duration = n.getMicroDuration();
		if (starttime == 0 && duration == 0) {
			final T sound = (T) wavmap[id];
			if (sound != null) {
				stop(sound, channel);
			}
		} else {
			for (SliceWav<T> slice : slicesound[id]) {
				if (slice.starttime == starttime && slice.duration == duration) {
					stop((T) slice.wav, channel);
					break;
				}
			}
		}
		if (!resumedVoices.isEmpty()) {
			final T resumed = resumedVoices.remove(channel);
			if (resumed != null) {
				stop(resumed, channel);
			}
		}
	}

	public void setVolume(Note n, float volume) {
		try {
			if (n == null) {
				return;
			} else {
				setVolume0(n, volume);
				for (Note ln : n.getLayeredNotes()) {
					setVolume0(ln, volume);
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	private final void setVolume0(Note n, float volume) {
		final int id = n.getWav();
		final int channel = channel(id, 0);
		if (id < 0) {
			return;
		}
		final long starttime = n.getMicroStarttime();
		final long duration = n.getMicroDuration();
		if (starttime == 0 && duration == 0) {
			final T sound = (T) wavmap[id];
			if (sound != null) {
				setVolume(sound, channel, volume);
			}
		} else {
			for (SliceWav<T> slice : slicesound[id]) {
				if (slice.starttime == starttime && slice.duration == duration) {
					setVolume((T) slice.wav, channel, volume);
					break;
				}
			}
		}
		if (!resumedVoices.isEmpty()) {
			final T resumed = resumedVoices.get(channel);
			if (resumed != null) {
				setVolume(resumed, channel, volume);
			}
		}
	}

	public void setGlobalPitch(float pitch) {
		this.globalPitch = pitch;
	}

	public float getGlobalPitch() {
		return this.globalPitch;
	}

	protected float getTimeStretchRate() {
		return this.timeStretchRate;
	}

	public float getProgress() {
		return (float)progress.get() / (float)noteMapSize;
	}

	public void disposeOld() {
		final long directBefore = JfrFrameDiagnostics.isEnabled() ? JfrFrameDiagnostics.directBufferMemoryUsed() : 0L;
		final Object jfrToken = JfrFrameDiagnostics.beginPreloadAsset("audio_dispose_old");
		final int prevsize = cache.size();
		cache.disposeOld();
		final int evicted = Math.max(0, prevsize - cache.size());
		if (evicted > 0) {
			preloadGcNeeded.set(true);
		}
		if (jfrToken != null) {
			JfrFrameDiagnostics.commitPreloadAsset(jfrToken, prevsize, evicted,
					directBefore, JfrFrameDiagnostics.directBufferMemoryUsed());
		}
	}

	/**
	 * Records an evicted or orphaned audio resource that may leave off-heap {@link ShortDirectPCM}
	 * memory awaiting GC Cleaner reclamation. Does NOT free native memory directly so active mixer
	 * voices, shared slices, resume tails, and external {@link PCM#sample} holders remain safe.
	 * Deduplicates by backing {@link ByteBuffer} identity via weak references so evicting many
	 * slices of one backing buffer never multiplies byte pressure or retains the buffer strongly.
	 */
	void recordReleasedAudioResource(Object resource) {
		preloadGcNeeded.set(true);
		evictedEntryCount.incrementAndGet();
		if (resource instanceof ShortDirectPCM direct && direct.sample != null) {
			final ByteBuffer backing = direct.sample;
			synchronized (releasedDirectLock) {
				drainCollectedDirectRefsLocked();
				final IdentityBufferRef probe = new IdentityBufferRef(backing, null);
				if (!releasedDirectRefs.contains(probe)) {
					releasedDirectRefs.add(new IdentityBufferRef(backing, releasedDirectQueue));
				}
			}
		}
	}

	/**
	 * Returns whether any audio eviction or orphaned direct-buffer release occurred since the
	 * previous consumption, and clears all pending reclamation counters.
	 */
	public boolean consumePreloadGcNeeded() {
		final boolean needed = preloadGcNeeded.getAndSet(false);
		if (needed) {
			synchronized (releasedDirectLock) {
				releasedDirectRefs.clear();
				drainCollectedDirectRefsLocked();
			}
			evictedEntryCount.set(0L);
		}
		return needed;
	}

	/**
	 * Pressure-gated variant of {@link #consumePreloadGcNeeded()}: returns {@code true} (and clears
	 * pending counters) only when at least one eviction/orphan occurred AND deduplicated non-live
	 * evicted {@link ShortDirectPCM} backing bytes reach {@code directByteThreshold} (or immediately
	 * when {@code directByteThreshold <= 0}). Process-wide non-audio {@link ByteBuffer} allocations
	 * (e.g. live BGA/FFmpeg/GL PBO buffers) are intentionally excluded so unrelated active native
	 * buffers never trigger audio preload GC when reclaimable evicted audio bytes are below threshold.
	 */
	public boolean consumePreloadGcIfThresholdReached(long directByteThreshold) {
		if (!preloadGcNeeded.get()) {
			return false;
		}
		if (directByteThreshold <= 0L) {
			return consumePreloadGcNeeded();
		}
		final long evictedBytes = getEvictedDirectBytesEstimate();
		if (evictedBytes >= directByteThreshold) {
			return consumePreloadGcNeeded();
		}
		return false;
	}

	/**
	 * Estimates how many bytes currently held in the JVM {@code direct} buffer pool exceed the
	 * deduplicated {@link ShortDirectPCM} backing buffers currently retained by this driver and its
	 * {@link #cache}.
	 */
	long estimateDirectPoolExcessBytes() {
		final long directUsed = JfrFrameDiagnostics.directBufferMemoryUsed();
		if (directUsed <= 0L) {
			return 0L;
		}
		final long liveDirect = estimateLiveDirectBytes();
		return Math.max(0L, directUsed - liveDirect);
	}

	long estimateCachedDirectBytes() {
		final java.util.Set<ByteBuffer> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		return cache.getStatistics(res -> {
			if (res instanceof ShortDirectPCM direct && direct.sample != null && seen.add(direct.sample)) {
				return direct.sample.capacity();
			}
			return 0L;
		}).estimatedBytes();
	}

	long getEvictedDirectBytesEstimate() {
		final java.util.Set<ByteBuffer> liveBuffers = collectLiveDirectBuffers();
		long total = 0L;
		synchronized (releasedDirectLock) {
			drainCollectedDirectRefsLocked();
			final java.util.Iterator<IdentityBufferRef> it = releasedDirectRefs.iterator();
			while (it.hasNext()) {
				final IdentityBufferRef ref = it.next();
				final ByteBuffer buf = ref.get();
				if (buf == null) {
					it.remove();
					continue;
				}
				if (liveBuffers.contains(buf)) {
					continue;
				}
				total += ref.capacity;
			}
		}
		return total;
	}

	private long estimateLiveDirectBytes() {
		long total = 0L;
		for (ByteBuffer buf : collectLiveDirectBuffers()) {
			total += Math.max(0L, buf.capacity());
		}
		return total;
	}

	private java.util.Set<ByteBuffer> collectLiveDirectBuffers() {
		final java.util.Set<ByteBuffer> live = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
		cache.getStatistics(res -> {
			if (res instanceof ShortDirectPCM direct && direct.sample != null) {
				live.add(direct.sample);
			}
			return 0L;
		});
		final T[] wavs = this.wavmap;
		if (wavs != null) {
			for (T w : wavs) {
				addDirectBacking(live, w);
			}
		}
		final SliceWav<T>[][] slices = this.slicesound;
		if (slices != null) {
			for (SliceWav<T>[] arr : slices) {
				if (arr != null) {
					for (SliceWav<T> sw : arr) {
						if (sw != null) {
							addDirectBacking(live, sw.wav);
						}
					}
				}
			}
		}
		for (AudioElement<T> el : soundmap.values()) {
			if (el != null) {
				addDirectBacking(live, el.audio);
			}
		}
		for (T[] row : additionalKeySounds) {
			if (row != null) {
				for (T sound : row) {
					addDirectBacking(live, sound);
				}
			}
		}
		for (T resumed : resumedVoices.values()) {
			addDirectBacking(live, resumed);
		}
		return live;
	}

	private static void addDirectBacking(java.util.Set<ByteBuffer> target, Object resource) {
		if (resource instanceof ShortDirectPCM direct && direct.sample != null) {
			target.add(direct.sample);
		}
	}

	private void drainCollectedDirectRefsLocked() {
		java.lang.ref.Reference<? extends ByteBuffer> polled;
		while ((polled = releasedDirectQueue.poll()) != null) {
			releasedDirectRefs.remove(polled);
		}
	}

	private static final class IdentityBufferRef extends WeakReference<ByteBuffer> {
		private final int identityHash;
		private final long capacity;

		IdentityBufferRef(ByteBuffer referent, ReferenceQueue<ByteBuffer> queue) {
			super(referent, queue);
			this.identityHash = System.identityHashCode(referent);
			this.capacity = Math.max(0L, referent.capacity());
		}

		@Override
		public int hashCode() {
			return identityHash;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof IdentityBufferRef other)) {
				return false;
			}
			final ByteBuffer a = get();
			final ByteBuffer b = other.get();
			return a != null && a == b;
		}
	}

	long getEvictedEntryCount() {
		return evictedEntryCount.get();
	}

	boolean isPreloadGcNeeded() {
		return preloadGcNeeded.get();
	}
	/**
	 * リソースを開放する
	 */
	public void dispose() {
		for (AudioElement<T> sound : soundmap.values()) {
			if (sound != null) {
				try { disposeKeySound(sound.audio); }
				catch (Throwable e) {
					Logger.getGlobal().log(java.util.logging.Level.WARNING, "Audio resource dispose failed", e);
				}
			}
		}
		soundmap.clear();
		resumedVoices.clear();
		wavmap = (T[]) new Object[0];
		slicesound = new SliceWav[0][0];
		for (int i = 0; i < additionalKeySounds.length; i++) {
			Arrays.fill(additionalKeySounds[i], null);
		}
		try {
			cache.dispose();
		} catch (Throwable e) {
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "Audio cache dispose failed", e);
		}
	}

	/**
	 * 音切りデータ
	 * 
	 * @author exch
	 *
	 * @param <T>
	 */
	static class SliceWav<T> {
		public final long starttime;
		public final long duration;
		public final T wav;

		public long playid = -1;

		public SliceWav(Note note, T wav) {
			this.starttime = note.getMicroStarttime();
			this.duration = note.getMicroDuration();
			this.wav = wav;
		}
	}

	class AudioCache extends ResourcePool<AudioKey, T> {

		public AudioCache(int maxgen) {
			super(maxgen);
		}

		private final AtomicLong loadAttempts = new AtomicLong();
		private final java.util.concurrent.ConcurrentHashMap<String, PCM> pcmMap = new java.util.concurrent.ConcurrentHashMap<>();
		private final Set<String> slicedPcmKeys = java.util.concurrent.ConcurrentHashMap.newKeySet();

		long getLoadAttempts() {
			return loadAttempts.get();
		}

		private T loadSlice(AudioKey key) {
            PCM wav = null;
			String matchedKey = null;
			for (SongResource resource : AudioDriver.getResources(key.resource)) {
				final String resourceKey = resource.cacheKey();
				wav = pcmMap.computeIfAbsent(resourceKey, k -> PCM.load(resource, AbstractAudioDriver.this));
				if (wav != null) {
					matchedKey = resourceKey;
					break;
				}
			}

            if (wav != null) {
                try {
                    final PCM slicewav = wav.slice(key.start, key.duration);
                    if (slicewav != null) {
                        T result = getKeySound(slicewav);
                        if (result != null && matchedKey != null) {
                            slicedPcmKeys.add(matchedKey);
                        }
                        return result;
                    }
                    return null;
                    // System.out.println("WAV slicing - Name:"
                    // + name + " ID:" + note.getWav() +
                    // " start:" + note.getStarttime() +
                    // " duration:" + note.getDuration());
                } catch (Throwable e) {
                    Logger.getGlobal().warning("音源(wav)ファイルスライシング失敗。" + e.getMessage());
                    e.printStackTrace();
                }
            }

            return null;
        }

		@Override
		protected T load(AudioKey key) {
		    loadAttempts.incrementAndGet();
		    Logger.getGlobal().fine("音源ファイルを読み込む中：" + key.resource.displayPath());

		    T sound = key.start == 0 && key.duration == 0 ? loadFull(key) : loadSlice(key);

		    if (sound != null && key.stretchRate != 1f && sound instanceof PCM<?>) {
				try {
					T stretched = (T) TimeStretchProcessor.stretch((PCM<?>) sound, key.stretchRate);
					if (stretched != sound) {
						recordReleasedAudioResource(sound);
					}
					sound = stretched;
				} catch (Throwable e) {
					Logger.getGlobal().warning("タイムストレッチ失敗: " + e.getMessage());
				}
		    }

		    if (sound == null) {
				Logger.getGlobal().warning("音源ファイル読み込み失敗：" + key.resource.displayPath());
            }
			return sound;
		}

		private T loadFull(AudioKey key) {
			for (SongResource resource : AudioDriver.getResources(key.resource)) {
				T sound = getKeySound(resource);
				if (sound != null) {
					return sound;
				}
			}
			return null;
		}

		
		@Override
		public synchronized void disposeOld() {
			clearTransientPcmMap();
			super.disposeOld();
		}

		@Override
		public synchronized void dispose() {
			clearTransientPcmMap();
			super.dispose();
		}

		private void clearTransientPcmMap() {
			if (!pcmMap.isEmpty()) {
				for (Map.Entry<String, PCM> entry : pcmMap.entrySet()) {
					if (!slicedPcmKeys.contains(entry.getKey())) {
						recordReleasedAudioResource(entry.getValue());
					}
				}
				pcmMap.clear();
			}
			slicedPcmKeys.clear();
		}


		@Override
		protected void dispose(T resource) {
			recordReleasedAudioResource(resource);
			disposeKeySound(resource);
		}
	}
	
	static class AudioElement<T> {
		public long id;
		/**
		 * 音源データ
		 */
		public final T audio;
		
		public AudioElement(T audio) {
			this.audio = audio;
		}		
	}
	
	/**
	 * AudioCache Key
	 * 
	 * @author exch
	 */
	static class AudioKey {
		/**
		 * Audio File path
		 */
		public final SongResource resource;
		/**
		 * Snapshotted cache key captured once at load-key creation so HashMap lookups do not
		 * re-stat the filesystem while subsequent reloads still observe file size/mtime changes.
		 */
		final String cacheKey;
		/**
		 * Audio start time(us)
		 */
		public final long start;
		/**
		 * Audio duration(us)
		 */
		public final long duration;
		/**
		 * Time stretch rate (1.0 = no stretch)
		 */
		public final float stretchRate;
		private final int hashCode;

		public AudioKey(SongResource resource, Note n, float stretchRate) {
			this(resource, n.getMicroStarttime(), n.getMicroDuration(), stretchRate);
		}

		AudioKey(SongResource resource, long start, long duration, float stretchRate) {
			this.resource = resource;
			this.cacheKey = resource.cacheKey();
			this.start = start;
			this.duration = duration;
			this.stretchRate = stretchRate;
			this.hashCode = java.util.Objects.hash(this.cacheKey, start, duration, stretchRate);
		}

		public boolean equals(Object o) {
			return o instanceof AudioKey key
					? hashCode == key.hashCode && start == key.start && duration == key.duration
							&& stretchRate == key.stretchRate && cacheKey.equals(key.cacheKey)
					: false;
		}
		
		public int hashCode() {
			return hashCode;
		}
	}
}
