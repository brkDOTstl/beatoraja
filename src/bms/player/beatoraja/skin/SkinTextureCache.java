package bms.player.beatoraja.skin;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.PixmapTextureData;
import com.badlogic.gdx.utils.BufferUtils;

/**
 * 使い終わったスキン画像の GL テクスチャを残し、同じ Pixmap から作るときに転送せず使い回す。描画スレッド専用。
 *
 * <p>通常の画面遷移では 1 つのテクスチャを 1 つの {@link Texture} が所有し、{@link Texture#dispose()} で
 * GL ハンドルを空きキャッシュへ移す。メニューからの同スキン再読み込み({@link SkinLoader#loadLiveReload})では、
 * 候補スキンの読み込み中も旧スキンがロールバック用に生きているため、同一の不変 Pixmap を参照カウントで一時共有し、
 * 再デコード・再転送を避ける。失敗して候補が破棄された場合は生存側のフィルタ/ラップ設定を復元する。</p>
 *
 * <p>次のスキンのテクスチャを前もって少しずつ転送しておくこともできる({@link #prepare})。これは上限に関係なく使え、
 * 次のスキンの読み込みで使われなければ {@link #discardPrepared()} で捨てる。</p>
 *
 * Keeps released skin GL textures (up to the configured idle budget), supports chunked ahead-of-time uploads
 * ({@link #prepare}) during decide screens, and allows ref-counted sharing of immutable live skin textures during
 * atomic in-game live reloads ({@link SkinLoader#loadLiveReload}) so unchanged large images are never re-decoded
 * or re-uploaded while preserving rollback safety. Render thread only.
 */
public final class SkinTextureCache {

	/** -Dbeatoraja.skinTextureCacheMB=N keeps up to N MB of textures not in use; 0 disables idle retention. */
	public static final String LIMIT_PROPERTY = "beatoraja.skinTextureCacheMB";
	/** Default idle texture budget enabled by {@link bms.player.beatoraja.MainController} unless overridden. */
	public static final long DEFAULT_GAME_LIMIT_MB = 512L;

	static final SkinTextureCache INSTANCE = new SkinTextureCache(
			Math.max(0L, Long.getLong(LIMIT_PROPERTY, 0L)) * 1024 * 1024);

	/** Point-in-time estimate of the textures kept without an owner. */
	public record Statistics(int idleCount, long idleBytes) {
	}

	private record Idle(Pixmap pixmap, boolean mipMaps, int handle, long bytes) {
	}

	private static final class SharedHandle {
		final Pixmap pixmap;
		final boolean mipMaps;
		final int handle;
		final long bytes;
		int refCount;
		final List<ManagedTexture> owners = new ArrayList<>(2);

		SharedHandle(Pixmap pixmap, boolean mipMaps, int handle, long bytes) {
			this.pixmap = pixmap;
			this.mipMaps = mipMaps;
			this.handle = handle;
			this.bytes = bytes;
		}
	}

	/** 1 回に転送する量。Apple M4 で 0.3 ms 程度。 / Uploaded at once; about 0.3 ms on an Apple M4. */
	private static final int PART_BYTES = 1024 * 1024;

	/** A texture whose first rows are uploaded. */
	private static final class Prepared {
		final Pixmap pixmap;
		final int handle;
		int rows;

		Prepared(Pixmap pixmap, int handle) {
			this.pixmap = pixmap;
			this.handle = handle;
		}

		void upload(int maxRows) {
			final int count = Math.min(maxRows, pixmap.getHeight() - rows);
			if (count <= 0) return;
			final ByteBuffer pixels = pixmap.getPixels().duplicate();
			final int stride = pixels.capacity() / pixmap.getHeight();
			pixels.limit((rows + count) * stride).position(rows * stride);
			Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, handle);
			Gdx.gl.glPixelStorei(GL20.GL_UNPACK_ALIGNMENT, 1);
			Gdx.gl.glTexSubImage2D(GL20.GL_TEXTURE_2D, 0, 0, rows, pixmap.getWidth(), count, pixmap.getGLFormat(),
					pixmap.getGLType(), pixels.slice());
			Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
			rows += count;
		}
	}

	private final List<Prepared> prepared = new ArrayList<>();
	private final IntBuffer bindingQuery = BufferUtils.newIntBuffer(16);
	private long limitBytes;
	/** 解放が古い順。 / Oldest release first. */
	private final ArrayDeque<Idle> idle = new ArrayDeque<>();
	/** Active live handles indexed by immutable Pixmap identity for O(1) live-reload reuse. */
	private final Map<Pixmap, List<SharedHandle>> live = new IdentityHashMap<>();
	private long idleBytes;

	SkinTextureCache(long limitBytes) {
		this.limitBytes = Math.max(0L, limitBytes);
	}

	/**
	 * Applies a runtime default idle cache budget when {@link #LIMIT_PROPERTY} was not explicitly set by the user.
	 * Headless tests that never invoke {@code MainController.create()} retain the static default of 0.
	 */
	public static void configureDefaultLimitMB(long megabytes) {
		if (System.getProperty(LIMIT_PROPERTY) != null) {
			return;
		}
		INSTANCE.setLimitBytes(Math.max(0L, megabytes) * 1024L * 1024L);
	}

	void setLimitBytes(long newLimitBytes) {
		this.limitBytes = Math.max(0L, newLimitBytes);
		while (idleBytes > limitBytes && !idle.isEmpty()) {
			delete(idle.removeFirst());
		}
	}

	boolean isEnabled() {
		return limitBytes > 0;
	}

	/**
	 * Uploads one more part of this Pixmap ahead of its use. Returns true once there is nothing left to do for it.
	 */
	boolean prepare(Pixmap pixmap) {
		if (pixmap.isDisposed()) return true;
		for (Idle entry : idle) {
			if (entry.pixmap == pixmap && !entry.mipMaps) return true;
		}
		Prepared entry = null;
		for (Prepared candidate : prepared) {
			if (candidate.pixmap == pixmap) entry = candidate;
		}
		if (entry == null) {
			entry = new Prepared(pixmap, Gdx.gl.glGenTexture());
			prepared.add(entry);
			Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, entry.handle);
			Gdx.gl.glTexImage2D(GL20.GL_TEXTURE_2D, 0, pixmap.getGLInternalFormat(), pixmap.getWidth(), pixmap.getHeight(),
					0, pixmap.getGLFormat(), pixmap.getGLType(), null);
			Gdx.gl.glBindTexture(GL20.GL_TEXTURE_2D, 0);
		}
		entry.upload(Math.max(1, PART_BYTES / Math.max(1, pixmap.getPixels().capacity() / pixmap.getHeight())));
		return entry.rows >= pixmap.getHeight();
	}

	/** 用意したが使われなかったテクスチャを捨てる。 / Deletes the prepared textures that nothing took. */
	void discardPrepared() {
		for (Prepared entry : prepared) Gdx.gl.glDeleteTexture(entry.handle);
		prepared.clear();
	}

	int preparedCount() {
		return prepared.size();
	}

	int liveHandleCount() {
		int total = 0;
		for (List<SharedHandle> list : live.values()) total += list.size();
		return total;
	}

	private Texture takePrepared(Pixmap pixmap, boolean trackLive) {
		for (Iterator<Prepared> iterator = prepared.iterator(); iterator.hasNext();) {
			Prepared entry = iterator.next();
			if (entry.pixmap == pixmap) {
				iterator.remove();
				entry.upload(pixmap.getHeight());
				final var data = new UploadedData(pixmap, false);
				if (isEnabled() || trackLive) {
					return attachLive(entry.handle, data, pixmap, false);
				}
				return new UploadedTexture(entry.handle, data);
			}
		}
		return null;
	}

	/** Returns an exclusive texture reusing a kept or prepared upload of this Pixmap, or null if there is none. */
	Texture reuse(Pixmap pixmap, boolean mipMaps) {
		return reuse(pixmap, mipMaps, false);
	}

	/**
	 * Returns a texture reusing a prepared, idle, or (when {@code allowLiveShare} is true) currently live upload
	 * of this exact immutable Pixmap, or null if none exists.
	 */
	Texture reuse(Pixmap pixmap, boolean mipMaps, boolean allowLiveShare) {
		if (pixmap == null || pixmap.isDisposed()) {
			return null;
		}
		if (!mipMaps) {
			final Texture taken = takePrepared(pixmap, allowLiveShare);
			if (taken != null) return taken;
		}
		for (Iterator<Idle> iterator = idle.iterator(); iterator.hasNext();) {
			Idle entry = iterator.next();
			if (entry.pixmap == pixmap && entry.mipMaps == mipMaps) {
				iterator.remove();
				idleBytes -= entry.bytes;
				return attachLive(entry.handle, new UploadedData(pixmap, mipMaps), pixmap, mipMaps);
			}
		}
		if (allowLiveShare) {
			final List<SharedHandle> handles = live.get(pixmap);
			if (handles != null) {
				for (SharedHandle shared : handles) {
					if (shared.mipMaps == mipMaps && shared.refCount > 0 && shared.handle != 0) {
						return new ManagedTexture(shared, new UploadedData(pixmap, mipMaps));
					}
				}
			}
		}
		return null;
	}

	/** Uploads the Pixmap to a new texture tracked in this cache (returns to idle on dispose when enabled). */
	Texture upload(Pixmap pixmap, boolean mipMaps) {
		return attachLive(Gdx.gl.glGenTexture(), new PixmapTextureData(pixmap, null, mipMaps, false), pixmap, mipMaps);
	}

	private ManagedTexture attachLive(int handle, PixmapTextureData data, Pixmap pixmap, boolean mipMaps) {
		final long rawBytes = (long) pixmap.getWidth() * pixmap.getHeight() * Integer.BYTES;
		final long bytes = mipMaps ? rawBytes * 4 / 3 : rawBytes;
		final SharedHandle shared = new SharedHandle(pixmap, mipMaps, handle, bytes);
		live.computeIfAbsent(pixmap, ignored -> new ArrayList<>(1)).add(shared);
		return new ManagedTexture(shared, data);
	}

	/** スキンの読み込み後に呼ぶ。Pixmap が解放済みのものは二度と一致しないので捨てる。 / Drops entries whose Pixmap is gone. */
	void trim() {
		for (Iterator<Idle> iterator = idle.iterator(); iterator.hasNext();) {
			Idle entry = iterator.next();
			if (entry.pixmap.isDisposed()) {
				iterator.remove();
				delete(entry);
			}
		}
	}

	void clear() {
		discardPrepared();
		while (!idle.isEmpty()) {
			delete(idle.removeFirst());
		}
	}

	Statistics statistics() {
		return new Statistics(idle.size(), idleBytes);
	}

	/** Releases the kept textures. Call while the GL context is still current. */
	public static void disposeIdle() {
		INSTANCE.clear();
	}

	public static Statistics getStatistics() {
		return INSTANCE.statistics();
	}

	private void delete(Idle entry) {
		idleBytes -= entry.bytes;
		Gdx.gl.glDeleteTexture(entry.handle);
	}

	private void removeLive(SharedHandle shared) {
		final List<SharedHandle> list = live.get(shared.pixmap);
		if (list != null) {
			list.remove(shared);
			if (list.isEmpty()) {
				live.remove(shared.pixmap);
			}
		}
	}

	/** Takes over the handle, or returns false if the texture should be deleted as usual. */
	private boolean keep(Pixmap pixmap, boolean mipMaps, int handle, long bytes) {
		if (bytes > limitBytes || pixmap.isDisposed()) {
			return false;
		}
		while (idleBytes + bytes > limitBytes) {
			delete(idle.removeFirst());
		}
		idle.addLast(new Idle(pixmap, mipMaps, handle, bytes));
		idleBytes += bytes;
		return true;
	}

	/** An ordinary texture whose contents are already in GL. */
	private static final class UploadedTexture extends Texture {
		UploadedTexture(int handle, UploadedData data) {
			super(GL20.GL_TEXTURE_2D, handle, data);
		}
	}

	private final class ManagedTexture extends Texture {
		private final SharedHandle shared;

		ManagedTexture(SharedHandle shared, PixmapTextureData data) {
			// load() はフィルタとラップも既定値へ戻す / load() also resets the filter and wrap to their defaults
			super(GL20.GL_TEXTURE_2D, shared.handle, data);
			this.shared = shared;
			shared.refCount++;
			shared.owners.add(this);
		}

		private void restoreSamplerState() {
			if (glHandle == 0) {
				return;
			}
			bindingQuery.clear();
			bindingQuery.put(0, 0);
			Gdx.gl.glGetIntegerv(GL20.GL_TEXTURE_BINDING_2D, bindingQuery);
			final int previousBinding = bindingQuery.get(0);
			Gdx.gl.glBindTexture(glTarget, glHandle);
			try {
				unsafeSetFilter(getMinFilter(), getMagFilter(), true);
				unsafeSetWrap(getUWrap(), getVWrap(), true);
			} finally {
				Gdx.gl.glBindTexture(glTarget, previousBinding);
			}
		}

		@Override
		public void dispose() {
			if (glHandle == 0) {
				return;
			}
			final int handle = glHandle;
			glHandle = 0;
			shared.owners.remove(this);
			shared.refCount--;
			if (shared.refCount > 0) {
				// Another live skin (e.g. rollback survivor) still owns this GL texture: restore its sampler state.
				if (!shared.owners.isEmpty()) {
					shared.owners.get(shared.owners.size() - 1).restoreSamplerState();
				}
				return;
			}
			removeLive(shared);
			if (!keep(shared.pixmap, shared.mipMaps, handle, shared.bytes)) {
				Gdx.gl.glDeleteTexture(handle);
			}
		}

		/** 中身を書き換えたテクスチャは Pixmap と一致しなくなるため、キャッシュ有効時または共有中は許可しない。 */
		@Override
		public void draw(Pixmap source, int x, int y) {
			if (isEnabled() || shared.refCount > 1) {
				throw new UnsupportedOperationException("Skin image textures are read-only while the texture cache is on");
			}
			super.draw(source, x, y);
		}
	}

	/** Describes the Pixmap already held by the GL texture; loading it uploads nothing. */
	private static final class UploadedData extends PixmapTextureData {
		UploadedData(Pixmap pixmap, boolean mipMaps) {
			super(pixmap, null, mipMaps, false);
		}

		@Override
		public TextureDataType getType() {
			return TextureDataType.Custom;
		}

		@Override
		public void consumeCustomData(int target) {
		}
	}
}
