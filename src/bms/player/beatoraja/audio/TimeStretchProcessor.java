package bms.player.beatoraja.audio;

import be.tarsos.dsp.AudioDispatcher;
import be.tarsos.dsp.AudioEvent;
import be.tarsos.dsp.AudioProcessor;
import be.tarsos.dsp.io.jvm.AudioDispatcherFactory;
import be.tarsos.dsp.WaveformSimilarityBasedOverlapAdd;
import be.tarsos.dsp.WaveformSimilarityBasedOverlapAdd.Parameters;

import java.util.Arrays;

/**
 * TarsosDSP WSOLA を使ったオフラインの PCM タイムストレッチ処理。
 * 
 * @author souki202
 */
public final class TimeStretchProcessor {

	private TimeStretchProcessor() {}

	public static PCM<?> stretch(PCM<?> pcm, float rate) {
		if (pcm == null || !Float.isFinite(rate) || rate <= 0f || rate == 1f) {
			return pcm;
		}
		final float[] samples = toFloatArray(pcm);
		if (samples.length == 0) {
			return pcm;
		}
		double estimate = Math.ceil(samples.length / (double) rate);
		if (estimate > Integer.MAX_VALUE - 1024) return pcm;

		WaveformSimilarityBasedOverlapAdd wsola = new WaveformSimilarityBasedOverlapAdd(
				Parameters.musicDefaults(rate, pcm.sampleRate));
		AudioDispatcher dispatcher;
		try {
			dispatcher = AudioDispatcherFactory.fromFloatArray(
					samples, pcm.sampleRate, wsola.getInputBufferSize(), wsola.getOverlap());
		} catch (Exception e) {
			return pcm; // dispatcher生成不可時はフォールバック
		}
		dispatcher.addAudioProcessor(wsola);

		SampleCollector collector = new SampleCollector((int) estimate + 1024);
		dispatcher.addAudioProcessor(collector);
		dispatcher.run();
		return collector.toPCM(pcm);
	}

	/** WSOLA reuses each output block. Copy it before the next dispatch. */
	private static final class SampleCollector implements AudioProcessor {
		private float[] data;
		private int size;

		SampleCollector(int capacity) {
			data = new float[capacity];
		}

		@Override
		public boolean process(AudioEvent event) {
			float[] block = event.getFloatBuffer();
			int end = Math.addExact(size, block.length);
			if (end > data.length) {
				long growth = data.length + data.length / 2L;
				data = Arrays.copyOf(data, Math.max(end, (int) Math.min(Integer.MAX_VALUE - 8L, growth)));
			}
			System.arraycopy(block, 0, data, size, block.length);
			size = end;
			return true;
		}

		@Override public void processingFinished() {}

		FloatPCM toPCM(PCM<?> source) {
			int length = size - size % source.channels;
			return new FloatPCM(source.channels, source.sampleRate, 0, length,
					length == data.length ? data : Arrays.copyOf(data, length));
		}
	}

	private static float[] toFloatArray(PCM<?> pcm) {
		if (pcm instanceof FloatPCM f) {
			float[] src = f.sample;
			float[] out = new float[f.len];
			System.arraycopy(src, f.start, out, 0, f.len);
			return out;
		} else if (pcm instanceof ShortPCM s) {
			short[] src = s.sample;
			float[] out = new float[s.len];
			for (int i = 0; i < s.len; i++) {
				out[i] = src[s.start + i] / (float) Short.MAX_VALUE;
			}
			return out;
		} else if (pcm instanceof ShortDirectPCM s) {
			java.nio.ByteBuffer src = (java.nio.ByteBuffer) s.sample;
			float[] out = new float[s.len];
			for (int i = 0; i < s.len; i++) {
				out[i] = src.getShort((s.start + i) * 2) / (float) Short.MAX_VALUE;
			}
			return out;
		} else if (pcm instanceof BytePCM b) {
			byte[] src = b.sample;
			float[] out = new float[b.len];
			for (int i = 0; i < b.len; i++) {
				out[i] = src[b.start + i] / 128f;
			}
			return out;
		}
		return new float[0];
	}
}
