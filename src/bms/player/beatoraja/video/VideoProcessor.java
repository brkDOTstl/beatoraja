package bms.player.beatoraja.video;

import com.badlogic.gdx.graphics.Texture;


public interface VideoProcessor {

	/** Immutable snapshot of a GPU-side 3-plane YUV420P video frame. */
	record YuvFrame(Texture yPlane, Texture uPlane, Texture vPlane, boolean bt709, boolean fullRange) {}

	/**
	 * 動画のフレームを取得する
	 * @return 動画のフレーム
	 */
	public abstract Texture getFrame(long time);

	/**
	 * Returns the current GPU YUV420P 3-plane frame when the video processor is using the YUV shader path,
	 * or {@code null} when using standard single-texture BGRA/RGBA rendering.
	 */
	default YuvFrame getYuvFrame(long time) {
		return null;
	}

	/**
	 * 動画の再生を開始する
	 * @param loop ループ再生する場合はtrue
	 */
	public abstract void play(long time, boolean loop);

	/**
	 * 動作の再生を停止する
	 */
	public abstract void stop();

	/**
	 * リソースを解放する
 	 */
	public abstract void dispose();	
}
