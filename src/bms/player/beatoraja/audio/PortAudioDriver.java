package bms.player.beatoraja.audio;

import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import com.portaudio.*;
import bms.player.beatoraja.AudioConfig;
import bms.player.beatoraja.Config;
import bms.player.beatoraja.song.SongResource;

/**
 * PortAudioドライバ
 * 
 * @author exch
 */
public class PortAudioDriver extends AbstractAudioDriver<PCM> implements Runnable {

	private static DeviceInfo[] devices;
	private static int activeDrivers;
	
	private volatile StreamLifecycle stream;

	/**
	 * ミキサー入力
	 */
	private final AudioMixer inputs;
	
	private volatile boolean stop = false;
	
	private final float[] buffer;
	
	private static final long DEFAULT_WASAPI_RECONNECT_INITIAL_DELAY_MS = 250L;
	private static final long DEFAULT_WASAPI_RECONNECT_MAX_DELAY_MS = 2000L;

	private final Object wasapiLifecycleLock = new Object();
	private final Thread mixer;
	private volatile WindowsWasapiEngine wasapiEngine;
	private volatile WindowsWasapiEngine wasapiOpeningEngine;
	private volatile AudioDiagnostics diagnostics;
	private volatile boolean disposed = false;
	private volatile boolean audioOutputReady = false;
	private volatile boolean wasapiReconnecting = false;
	private volatile int wasapiReconnectCount = 0;
	private long wasapiGeneration = 0L;
	private Thread wasapiReconnectThread;
	private final Set<WindowsWasapiEngine> pendingExitEngines = new HashSet<>();
	private final List<AudioDiagnostics> pendingCloseDiagnostics = new ArrayList<>();
	private boolean inputsClosed = false;
	private WasapiBackend wasapiBackend;
	private WasapiConfig wasapiConfig;
	private AudioConfig wasapiAudioConfig;
	private long wasapiInitTimeoutMs;
	private long wasapiJoinTimeoutMs;
	private long wasapiReconnectInitialDelayMs = DEFAULT_WASAPI_RECONNECT_INITIAL_DELAY_MS;
	private long wasapiReconnectMaxDelayMs = DEFAULT_WASAPI_RECONNECT_MAX_DELAY_MS;
	private boolean wasapiExplicitDevice;
	private volatile String wasapiPinnedEndpointId;

	public static synchronized DeviceInfo[] getDevices() {
		if(devices == null) {
			PortAudio.initialize();
			try {
				Logger.getGlobal().info("PortAudio initialized : " + PortAudio.getVersionText());

				devices = new DeviceInfo[PortAudio.getDeviceCount()];
				for(int i = 0;i < devices.length;i++) {
					devices[i] = PortAudio.getDeviceInfo(i);
				}
				logDevices(devices);
			} catch (RuntimeException | Error e) {
				devices = null;
				try {
					PortAudio.terminate();
				} catch (Throwable cleanupFailure) {
					e.addSuppressed(cleanupFailure);
				}
				throw e;
			}
		}
		return devices;
	}

	private static synchronized DeviceInfo[] acquireDevices() {
		DeviceInfo[] result = getDevices();
		activeDrivers++;
		return result;
	}

	private static synchronized void releasePortAudio() {
		if (--activeDrivers == 0) {
			try {
				PortAudio.terminate();
			} finally {
				devices = null;
			}
		}
	}

	public static String getUnavailableMessage(Throwable e) {
		String message = e.getMessage() != null ? e.getMessage() : e.toString();
		if(e instanceof UnsatisfiedLinkError || message.contains("jportaudio")) {
			return message + "。PortAudioを使用するには natives に libjportaudio.dylib(macOS) または "
					+ "libjportaudio.so(Linux) を配置し、-Djava.library.path=./natives を指定してください。";
		}
		return message;
	}

	@FunctionalInterface
	interface FallbackStreamOpener {
		StreamOpenResult open(AudioConfig audioConfig, int framesPerBuffer, int flags);
	}

	public PortAudioDriver(Config config) {
		this(config, WasapiConfig.fromSystemProperties(), null, null, 0L, 0L,
				DEFAULT_WASAPI_RECONNECT_INITIAL_DELAY_MS, DEFAULT_WASAPI_RECONNECT_MAX_DELAY_MS);
	}

	PortAudioDriver(Config config, WasapiConfig wasapiConfig, WasapiBackend injectedWasapiBackend) {
		this(config, wasapiConfig, injectedWasapiBackend, null, 0L, 0L,
				DEFAULT_WASAPI_RECONNECT_INITIAL_DELAY_MS, DEFAULT_WASAPI_RECONNECT_MAX_DELAY_MS);
	}

	PortAudioDriver(Config config, WasapiConfig wasapiConfig, WasapiBackend injectedWasapiBackend,
			FallbackStreamOpener injectedPortAudioFallback, long wasapiInitTimeoutMs, long wasapiJoinTimeoutMs) {
		this(config, wasapiConfig, injectedWasapiBackend, injectedPortAudioFallback,
				wasapiInitTimeoutMs, wasapiJoinTimeoutMs,
				DEFAULT_WASAPI_RECONNECT_INITIAL_DELAY_MS, DEFAULT_WASAPI_RECONNECT_MAX_DELAY_MS);
	}

	PortAudioDriver(Config config, WasapiConfig wasapiConfig, WasapiBackend injectedWasapiBackend,
			FallbackStreamOpener injectedPortAudioFallback, long wasapiInitTimeoutMs, long wasapiJoinTimeoutMs,
			long wasapiReconnectInitialDelayMs, long wasapiReconnectMaxDelayMs) {
		super(config.getSongResourceGen());
		AudioConfig audioConfig = config.getAudioConfig();
		channels = 2;
		this.wasapiAudioConfig = audioConfig;
		this.wasapiConfig = wasapiConfig;
		this.wasapiInitTimeoutMs = wasapiInitTimeoutMs;
		this.wasapiJoinTimeoutMs = wasapiJoinTimeoutMs;
		this.wasapiReconnectInitialDelayMs = wasapiReconnectInitialDelayMs > 0L
				? wasapiReconnectInitialDelayMs : DEFAULT_WASAPI_RECONNECT_INITIAL_DELAY_MS;
		this.wasapiReconnectMaxDelayMs = Math.max(this.wasapiReconnectInitialDelayMs,
				wasapiReconnectMaxDelayMs > 0L ? wasapiReconnectMaxDelayMs : DEFAULT_WASAPI_RECONNECT_MAX_DELAY_MS);
//		System.out.println( "  deviceId    = " + deviceId );
//		System.out.println( "  sampleRate  = " + sampleRate );
//		System.out.println( "  device name = " + deviceInfo.name );

		int framesPerBuffer = audioConfig.getDeviceBufferSize();
//		System.out.println( "  suggestedLatency = " + streamParameters.suggestedLatency );

		// Keep PortAudio clipping enabled as a safety net behind the mixer clamp (#903).
		int flags = PortAudio.FLAG_DITHER_OFF;

		inputs = new AudioMixer(audioConfig.getDeviceSimultaneousSources(), channels);
		inputs.setAlwaysLimitOutput(true);
		inputs.setMasterEqualizer(audioConfig.getEqualizerSettings());
		inputs.setEffects(audioConfig.getEffectSettings());

		WindowsWasapiEngine openedWasapi;
		try {
			openedWasapi = tryStartWasapi(audioConfig, wasapiConfig, injectedWasapiBackend,
					wasapiInitTimeoutMs, wasapiJoinTimeoutMs);
		} catch (RuntimeException | Error e) {
			stop = true;
			disposed = true;
			audioOutputReady = false;
			wasapiBackend = null;
			inputs.close();
			AudioDiagnostics diag = diagnostics;
			if (diag != null) {
				diag.close();
				diagnostics = null;
			}
			throw e;
		}
		if (openedWasapi != null) {
			this.stream = null;
			this.buffer = null;
			this.mixer = null;
			return;
		}
		this.wasapiEngine = null;
		this.wasapiBackend = null;

		mixer = new Thread(this, "PortAudio Mixer");
		mixer.setPriority(Thread.MAX_PRIORITY);
		if (injectedPortAudioFallback != null) {
			try {
				StreamOpenResult openResult = injectedPortAudioFallback.open(audioConfig, framesPerBuffer, flags);
				setSampleRate(openResult.sampleRate());
				stream = new StreamLifecycle(openResult.stream(), () -> { });
				buffer = new float[openResult.framesPerBuffer() * channels];
				inputs.ensureBusCapacity(openResult.framesPerBuffer());
				inputs.resetOutputLimiter();
				stream.start();
				diagnostics = AudioDiagnostics.createIfEnabled("PortAudio", audioConfig, getSampleRate(), channels,
						openResult.framesPerBuffer());
				if (diagnostics != null) {
					diagnostics.attachMixer(inputs);
					diagnostics.start();
				}
				mixer.start();
				return;
			} catch (RuntimeException | Error e) {
				stop = true;
				inputs.close();
				if (diagnostics != null) diagnostics.close();
				if (stream != null) stream.close();
				throw e;
			}
		}
		DeviceInfo[] devices = acquireDevices();
		try {
			int deviceId = getDeviceId(audioConfig, devices);
			StreamOpenResult openResult = openStreamWithFallback(audioConfig, devices, deviceId, framesPerBuffer, flags);
			stream = new StreamLifecycle(openResult.stream(), PortAudioDriver::releasePortAudio);
			buffer = new float[openResult.framesPerBuffer() * channels];
			inputs.ensureBusCapacity(openResult.framesPerBuffer());
			inputs.resetOutputLimiter();
			stream.start();
			stream.logInfo(openResult.deviceId());
			diagnostics = AudioDiagnostics.createIfEnabled("PortAudio", audioConfig, getSampleRate(), channels,
					openResult.framesPerBuffer());
			if (diagnostics != null) {
				diagnostics.attachMixer(inputs);
				diagnostics.start();
			}
			mixer.start();
		} catch (RuntimeException | Error e) {
			stop = true;
			if (diagnostics != null) diagnostics.close();
			if (stream != null) {
				stream.close();
			} else {
				try {
					releasePortAudio();
				} catch (Throwable cleanupFailure) {
					e.addSuppressed(cleanupFailure);
				}
			}
			throw e;
		}
	}

	private WindowsWasapiEngine tryStartWasapi(AudioConfig audioConfig, WasapiConfig wasapiConfig,
			WasapiBackend injectedBackend, long initTimeoutMs, long joinTimeoutMs) {
		if (wasapiConfig == null || !wasapiConfig.isEnabled()) {
			return null;
		}
		if (WasapiConfig.isExplicitNonWasapiHostApi(audioConfig.getDriverName())) {
			Logger.getGlobal().info("WASAPI skipped: configured audio device uses non-WASAPI host API ("
					+ audioConfig.getDriverName() + ")");
			return null;
		}
		WasapiBackend backend = injectedBackend != null ? injectedBackend : WindowsWasapiNativeBackend.getOrCreate();
		if (backend == null) {
			return null;
		}
		this.wasapiBackend = backend;
		final long initialGen = 1L;
		final AtomicReference<WindowsWasapiEngine> engineRef = new AtomicReference<>();
		WindowsWasapiEngine.OpenAttempt attempt = WindowsWasapiEngine.openAttempt(
				backend,
				wasapiConfig,
				audioConfig.getDriverName(),
				null,
				audioConfig.getSampleRate(),
				inputs::mix,
				this::getGlobalPitch,
				this::getTimeStretchRate,
				System::nanoTime,
				initTimeoutMs,
				joinTimeoutMs,
				() -> onWasapiWorkerExit(initialGen, engineRef.get()),
				engineRef::set);
		switch (attempt.outcome()) {
			case SKIPPED, FALLBACK_SAFE -> {
				this.wasapiBackend = null;
				return null;
			}
			case DEVICE_IDENTITY_UNRESOLVED -> {
				this.wasapiBackend = null;
				throw new IllegalStateException("WASAPI explicit device identity could not be resolved ("
						+ attempt.detail() + "); refusing PortAudio fallback to avoid switching audio devices");
			}
			case CLEANUP_UNCONFIRMED -> {
				this.wasapiBackend = null;
				throw new IllegalStateException("WASAPI initialization cleanup not confirmed ("
						+ attempt.detail() + "); refusing unsafe PortAudio fallback");
			}
			case READY -> {
				// Proceed to wire diagnostics and start the engine.
			}
		}

		WindowsWasapiEngine engine = attempt.engine();
		try {
			WindowsWasapiEngine.OpenInfo info = engine.getOpenInfo();
			setSampleRate(info.sampleRate());
			inputs.ensureBusCapacity(info.actualBufferFrames());
			inputs.resetOutputLimiter();
			diagnostics = AudioDiagnostics.createIfEnabled("WASAPI-" + info.activeMode(), audioConfig,
					getSampleRate(), channels, info.periodFrames());
			if (diagnostics != null) diagnostics.attachMixer(inputs);
			engine.setDiagnostics(diagnostics);
			if (diagnostics != null) diagnostics.start();
			if (engine.start()) {
				String driverName = audioConfig.getDriverName();
				synchronized (wasapiLifecycleLock) {
					this.wasapiExplicitDevice = driverName != null && !driverName.isBlank();
					this.wasapiPinnedEndpointId = this.wasapiExplicitDevice ? info.endpointId() : null;
					this.wasapiGeneration = initialGen;
					this.wasapiEngine = engine;
					this.pendingExitEngines.add(engine);
					this.audioOutputReady = true;
				}
				engine.confirmActiveOwner();
				return engine;
			}
			Logger.getGlobal().warning("WASAPI stream failed to start; verifying cleanup before fallback");
		} catch (RuntimeException | Error e) {
			Logger.getGlobal().log(java.util.logging.Level.WARNING,
					"WASAPI startup failed; verifying cleanup", e);
			if (diagnostics != null) {
				diagnostics.close();
				diagnostics = null;
			}
			boolean exited = engine.abortAndConfirmExited();
			this.wasapiBackend = null;
			if (e instanceof Error) {
				throw e;
			}
			if (!exited) {
				IllegalStateException unconfirmed = new IllegalStateException(
						"WASAPI startup failed and worker cleanup was not confirmed; refusing unsafe PortAudio fallback", e);
				throw unconfirmed;
			}
			return null;
		}
		if (diagnostics != null) {
			diagnostics.close();
			diagnostics = null;
		}
		boolean exited = engine.abortAndConfirmExited();
		this.wasapiBackend = null;
		if (!exited) {
			throw new IllegalStateException(
					"WASAPI stream start did not complete and worker cleanup was not confirmed; refusing unsafe PortAudio fallback");
		}
		Logger.getGlobal().warning("WASAPI stream failed to start (worker exited cleanly); falling back to PortAudio");
		return null;
	}

	private boolean drainDisposedCleanupLocked(List<AudioDiagnostics> diagsOut) {
		if (!disposed) {
			return false;
		}
		if (wasapiReconnectThread != null && wasapiReconnectThread.isAlive()) {
			return false;
		}
		if (wasapiOpeningEngine != null) {
			if (!wasapiOpeningEngine.isWorkerAlive() || wasapiOpeningEngine.hasWorkerExited()) {
				pendingExitEngines.remove(wasapiOpeningEngine);
				wasapiOpeningEngine = null;
			} else {
				return false;
			}
		}
		Iterator<WindowsWasapiEngine> it = pendingExitEngines.iterator();
		while (it.hasNext()) {
			WindowsWasapiEngine engine = it.next();
			if (engine == null || !engine.isWorkerAlive() || engine.hasWorkerExited()) {
				it.remove();
			}
		}
		if (!pendingExitEngines.isEmpty()) {
			return false;
		}
		if (diagnostics != null) {
			pendingCloseDiagnostics.add(diagnostics);
			diagnostics = null;
		}
		if (!pendingCloseDiagnostics.isEmpty()) {
			diagsOut.addAll(pendingCloseDiagnostics);
			pendingCloseDiagnostics.clear();
		}
		if (!inputsClosed) {
			inputsClosed = true;
			return true;
		}
		return false;
	}

	private void completeDisposedCleanupIfReady() {
		List<AudioDiagnostics> diagsToClose = null;
		boolean shouldCloseInputs;
		synchronized (wasapiLifecycleLock) {
			List<AudioDiagnostics> drained = new ArrayList<>();
			shouldCloseInputs = drainDisposedCleanupLocked(drained);
			if (!drained.isEmpty()) {
				diagsToClose = drained;
			}
		}
		if (diagsToClose != null) {
			for (AudioDiagnostics diag : diagsToClose) {
				if (diag != null) {
					diag.close();
				}
			}
		}
		if (shouldCloseInputs) {
			inputs.close();
		}
	}

	private void onWasapiWorkerExit(long gen, WindowsWasapiEngine exitedEngine) {
		AudioDiagnostics reconnectDiagToClose = null;
		List<AudioDiagnostics> disposedDiagsToClose = null;
		boolean shouldCloseInputs = false;
		synchronized (wasapiLifecycleLock) {
			pendingExitEngines.remove(exitedEngine);
			if (wasapiOpeningEngine == exitedEngine) {
				wasapiOpeningEngine = null;
			}
			if (disposed) {
				List<AudioDiagnostics> drained = new ArrayList<>();
				shouldCloseInputs = drainDisposedCleanupLocked(drained);
				if (!drained.isEmpty()) {
					disposedDiagsToClose = drained;
				}
			} else {
				if (gen != wasapiGeneration || exitedEngine != wasapiEngine) {
					return;
				}
				audioOutputReady = false;
				inputs.clearActiveInputs();
				if (wasapiConfig != null && wasapiConfig.isAutoReconnect() && exitedEngine.wasDeviceInvalidated()) {
					reconnectDiagToClose = diagnostics;
					diagnostics = null;
					final long reconnectGen = ++wasapiGeneration;
					wasapiReconnecting = true;
					Thread supervisor = new Thread(
							() -> runWasapiReconnectSupervisor(reconnectGen, exitedEngine),
							"WASAPI Reconnect");
					supervisor.setDaemon(true);
					wasapiReconnectThread = supervisor;
					Logger.getGlobal().warning("WASAPI device invalidated ("
							+ WasapiBackend.formatHr(exitedEngine.getFatalHr())
							+ "); starting strict-endpoint auto-reconnect supervisor"
							+ (wasapiExplicitDevice ? " (pinnedEndpointId=" + wasapiPinnedEndpointId + ")" : " (default endpoint)"));
					supervisor.start();
				} else {
					stop = true;
					disposed = true;
					wasapiReconnecting = false;
					wasapiGeneration++;
					List<AudioDiagnostics> drained = new ArrayList<>();
					shouldCloseInputs = drainDisposedCleanupLocked(drained);
					if (!drained.isEmpty()) {
						disposedDiagsToClose = drained;
					}
				}
			}
		}
		if (reconnectDiagToClose != null) {
			reconnectDiagToClose.close();
		}
		if (disposedDiagsToClose != null) {
			for (AudioDiagnostics diag : disposedDiagsToClose) {
				if (diag != null) {
					diag.close();
				}
			}
		}
		if (shouldCloseInputs) {
			inputs.close();
		}
	}

	private void runWasapiReconnectSupervisor(long expectedGen, WindowsWasapiEngine failedEngine) {
		try {
			final long joinMs = wasapiJoinTimeoutMs > 0L ? wasapiJoinTimeoutMs : 2000L;
			if (!failedEngine.awaitWorkerExit(joinMs)) {
				synchronized (wasapiLifecycleLock) {
					stop = true;
					disposed = true;
					audioOutputReady = false;
					wasapiReconnecting = false;
					wasapiGeneration++;
					if (wasapiReconnectThread == Thread.currentThread()) {
						wasapiReconnectThread = null;
					}
				}
				Logger.getGlobal().warning("WASAPI reconnect aborted: previous worker did not exit within "
						+ joinMs + "ms (CLEANUP_UNCONFIRMED)");
				return;
			}

			long delayMs = wasapiReconnectInitialDelayMs;
			final String pinnedId = wasapiExplicitDevice ? wasapiPinnedEndpointId : null;
			while (true) {
				synchronized (wasapiLifecycleLock) {
					if (disposed || wasapiGeneration != expectedGen) {
						return;
					}
					try {
						wasapiLifecycleLock.wait(delayMs);
					} catch (InterruptedException e) {
						if (disposed || wasapiGeneration != expectedGen) {
							return;
						}
					}
					if (disposed || wasapiGeneration != expectedGen) {
						return;
					}
				}
				delayMs = Math.min(wasapiReconnectMaxDelayMs, Math.max(delayMs, delayMs * 2L));

				final AtomicReference<WindowsWasapiEngine> candidateRef = new AtomicReference<>();
				final AtomicLong publishedGenRef = new AtomicLong(-1L);
				WindowsWasapiEngine.OpenAttempt attempt = WindowsWasapiEngine.openAttempt(
						wasapiBackend,
						wasapiConfig,
						wasapiAudioConfig.getDriverName(),
						pinnedId,
						wasapiAudioConfig.getSampleRate(),
						inputs::mix,
						this::getGlobalPitch,
						this::getTimeStretchRate,
						System::nanoTime,
						wasapiInitTimeoutMs,
						wasapiJoinTimeoutMs,
						() -> onWasapiWorkerExit(publishedGenRef.get(), candidateRef.get()),
						engine -> {
							candidateRef.set(engine);
							boolean cancelNow = false;
							synchronized (wasapiLifecycleLock) {
								if (disposed || wasapiGeneration != expectedGen) {
									cancelNow = true;
								} else {
									wasapiOpeningEngine = engine;
									pendingExitEngines.add(engine);
								}
							}
							if (cancelNow) {
								engine.abortAndConfirmExited();
							} else {
								engine.armDeferredExitHook();
							}
						});

				if (attempt.outcome() == WindowsWasapiEngine.OpenOutcome.CLEANUP_UNCONFIRMED) {
					WindowsWasapiEngine stuckCandidate = candidateRef.get();
					synchronized (wasapiLifecycleLock) {
						if (wasapiOpeningEngine == stuckCandidate) {
							wasapiOpeningEngine = null;
						}
						if (stuckCandidate != null) {
							pendingExitEngines.add(stuckCandidate);
						}
						stop = true;
						disposed = true;
						audioOutputReady = false;
						wasapiReconnecting = false;
						wasapiGeneration++;
					}
					if (stuckCandidate != null) {
						stuckCandidate.armDeferredExitHook();
					}
					Logger.getGlobal().warning("WASAPI reconnect permanently aborted: CLEANUP_UNCONFIRMED ("
							+ attempt.detail() + ")");
					return;
				}
				if (attempt.outcome() != WindowsWasapiEngine.OpenOutcome.READY || attempt.engine() == null) {
					WindowsWasapiEngine failedCandidate = candidateRef.get();
					synchronized (wasapiLifecycleLock) {
						if (wasapiOpeningEngine == failedCandidate) {
							wasapiOpeningEngine = null;
						}
						if (failedCandidate != null
								&& (!failedCandidate.isWorkerAlive() || failedCandidate.hasWorkerExited())) {
							pendingExitEngines.remove(failedCandidate);
						}
						if (disposed || wasapiGeneration != expectedGen) {
							return;
						}
					}
					continue;
				}

				final WindowsWasapiEngine newEngine = attempt.engine();
				boolean revokedBeforeStart;
				synchronized (wasapiLifecycleLock) {
					revokedBeforeStart = disposed || wasapiGeneration != expectedGen;
					if (revokedBeforeStart) {
						if (wasapiOpeningEngine == newEngine) {
							wasapiOpeningEngine = null;
						}
						pendingExitEngines.add(newEngine);
					}
				}
				if (revokedBeforeStart) {
					newEngine.armDeferredExitHook();
					newEngine.dispose();
					return;
				}

				AudioDiagnostics newDiag = null;
				boolean started = false;
				try {
					WindowsWasapiEngine.OpenInfo info = newEngine.getOpenInfo();
					setSampleRate(info.sampleRate());
					inputs.clearActiveInputs();
					inputs.ensureBusCapacity(info.actualBufferFrames());
					inputs.resetOutputLimiter();
					newDiag = AudioDiagnostics.createIfEnabled("WASAPI-" + info.activeMode(), wasapiAudioConfig,
							getSampleRate(), channels, info.periodFrames());
					if (newDiag != null) newDiag.attachMixer(inputs);
					newEngine.setDiagnostics(newDiag);
					if (newDiag != null) newDiag.start();
					started = newEngine.start();
				} catch (RuntimeException e) {
					if (!disposed) {
						Logger.getGlobal().log(java.util.logging.Level.WARNING,
								"WASAPI reconnect stream start failed", e);
					}
					started = false;
				}

				if (!started) {
					boolean alreadyDisposed;
					synchronized (wasapiLifecycleLock) {
						alreadyDisposed = disposed || wasapiGeneration != expectedGen;
						if (alreadyDisposed) {
							if (wasapiOpeningEngine == newEngine) {
								wasapiOpeningEngine = null;
							}
							pendingExitEngines.add(newEngine);
							if (newDiag != null) {
								pendingCloseDiagnostics.add(newDiag);
							}
						}
					}
					if (alreadyDisposed) {
						newEngine.armDeferredExitHook();
						newEngine.dispose();
						return;
					}
					newEngine.dispose();
					boolean exited = !newEngine.isWorkerAlive() || newEngine.hasWorkerExited();
					boolean closeDiagNow = false;
					boolean abortPermanently = false;
					synchronized (wasapiLifecycleLock) {
						if (wasapiOpeningEngine == newEngine) {
							wasapiOpeningEngine = null;
						}
						if (exited) {
							pendingExitEngines.remove(newEngine);
							closeDiagNow = (newDiag != null);
							if (disposed || wasapiGeneration != expectedGen) {
								abortPermanently = true;
							}
						} else {
							pendingExitEngines.add(newEngine);
							if (newDiag != null) {
								pendingCloseDiagnostics.add(newDiag);
							}
							stop = true;
							disposed = true;
							audioOutputReady = false;
							wasapiReconnecting = false;
							wasapiGeneration++;
							abortPermanently = true;
						}
					}
					if (closeDiagNow) {
						newDiag.close();
					}
					if (!exited) {
						newEngine.armDeferredExitHook();
						Logger.getGlobal().warning("WASAPI reconnect permanently aborted: failed start worker did not exit");
					}
					if (abortPermanently) {
						return;
					}
					continue;
				}

				boolean published = false;
				synchronized (wasapiLifecycleLock) {
					if (wasapiOpeningEngine == newEngine) {
						wasapiOpeningEngine = null;
					}
					if (!disposed && wasapiGeneration == expectedGen) {
						final long activeGen = ++wasapiGeneration;
						publishedGenRef.set(activeGen);
						wasapiEngine = newEngine;
						pendingExitEngines.add(newEngine);
						diagnostics = newDiag;
						audioOutputReady = true;
						wasapiReconnecting = false;
						wasapiReconnectCount++;
						if (wasapiReconnectThread == Thread.currentThread()) {
							wasapiReconnectThread = null;
						}
						published = true;
					} else {
						pendingExitEngines.add(newEngine);
						if (newDiag != null) {
							pendingCloseDiagnostics.add(newDiag);
						}
					}
				}
				if (!published) {
					newEngine.armDeferredExitHook();
					newEngine.dispose();
					return;
				}
				WindowsWasapiEngine.OpenInfo info = newEngine.getOpenInfo();
				Logger.getGlobal().info("WASAPI stream reconnected successfully (count=" + wasapiReconnectCount
						+ ", mode=" + info.activeMode() + ", endpointId=" + info.endpointId() + ")");
				newEngine.confirmActiveOwner();
				return;
			}
		} finally {
			boolean shouldCleanup;
			synchronized (wasapiLifecycleLock) {
				if (wasapiReconnectThread == Thread.currentThread()) {
					wasapiReconnectThread = null;
					wasapiReconnecting = false;
				}
				shouldCleanup = disposed;
			}
			if (shouldCleanup) {
				completeDisposedCleanupIfReady();
			}
		}
	}

	WindowsWasapiEngine.OpenInfo getWasapiOpenInfo() {
		WindowsWasapiEngine engine = wasapiEngine;
		return engine != null ? engine.getOpenInfo() : null;
	}

	WindowsWasapiEngine.Summary getWasapiSummary() {
		WindowsWasapiEngine engine = wasapiEngine;
		return engine != null ? engine.getSummary() : null;
	}

	boolean isWasapiReconnecting() {
		return wasapiReconnecting;
	}

	boolean isAudioOutputReady() {
		return audioOutputReady;
	}

	int getWasapiReconnectCount() {
		return wasapiReconnectCount;
	}

	String getWasapiPinnedEndpointId() {
		return wasapiPinnedEndpointId;
	}

	private static PortAudioAsioDiagnostics.BufferSizes getAsioBufferSizes(int deviceId, DeviceInfo deviceInfo) {
		if (getHostApiType(deviceInfo) != PortAudio.HOST_API_TYPE_ASIO) return null;
		try {
			if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
				Logger.getGlobal().info("PortAudio ASIO buffer sizes unavailable : Windows-only diagnostic");
				return null;
			}
			var sizes = PortAudioAsioDiagnostics.getBufferSizes(deviceId);
			Logger.getGlobal().info("PortAudio ASIO buffer sizes : device=" + deviceId
					+ ", minFrames=" + sizes.minimum() + ", maxFrames=" + sizes.maximum()
					+ ", preferredFrames=" + sizes.preferred() + ", granularity=" + sizes.granularity());
			return sizes;
		} catch (RuntimeException | LinkageError e) {
			Logger.getGlobal().log(java.util.logging.Level.WARNING,
					"PortAudio ASIO buffer sizes unavailable : device=" + deviceId, e);
			return null;
		}
	}

	static int adjustAsioBufferSize(int deviceId, int requestedFrames, PortAudioAsioDiagnostics.BufferSizes sizes) {
		if (sizes == null || sizes.minimum() <= 0) return requestedFrames;
		int min = sizes.minimum();
		int max = sizes.maximum() >= min ? sizes.maximum() : Integer.MAX_VALUE;
		int step = sizes.granularity();
		int frames = Math.max(min, Math.min(requestedFrames, max));
		String reason = requestedFrames < min ? "below ASIO minimum" : "above ASIO maximum";
		if (step == 0 && sizes.preferred() >= min && sizes.preferred() <= max) {
			frames = sizes.preferred();
			reason = "fixed ASIO buffer";
		} else if (step > 0) {
			int remainder = (frames - min) % step;
			if (remainder != 0) {
				long next = (long) frames + step - remainder;
				frames = next <= max ? (int) next : frames - remainder;
				reason = "ASIO step alignment";
			}
		} else if (step == -1) {
			int aligned = min;
			while (aligned < frames && aligned <= max / 2) aligned *= 2;
			if (aligned != frames) reason = "ASIO power-of-two alignment";
			frames = aligned;
		}
		if (frames != requestedFrames) {
			Logger.getGlobal().info("PortAudio ASIO buffer size adjusted : device=" + deviceId
					+ ", requestedFrames=" + requestedFrames + ", effectiveFrames=" + frames
					+ ", reason=" + reason);
		}
		return frames;
	}

	/**
	 * Clamps a mixed sample to [-1, 1]. Integer host formats (e.g. ASIO int24/int32) wrap
	 * out-of-range floats to the opposite extreme, which is audible as a pop (#903).
	 */
	static float clampSample(float sample) {
		return sample > 1f ? 1f : (sample < -1f ? -1f : sample);
	}

	private static boolean isWriteTimeout(Throwable failure) {
		// The bundled JNI binding reports PortAudio's paTimedOut as a RuntimeException with this message.
		return failure instanceof RuntimeException && "Wait timed out".equals(failure.getMessage());
	}

	/** Owns one native stream and releases PortAudio only after that stream is closed. */
	static final class StreamLifecycle {
		private static final long STARTUP_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
		private static final long POLL_NANOS = TimeUnit.MICROSECONDS.toNanos(100);
		private final BlockingStream nativeStream;
		private final Runnable release;
		private volatile boolean closed;
		private volatile boolean abortAttempted;
		private boolean closeRequested;
		private int activeOperations;
		private long writeAttempts;
		private long writesCompleted;
		private long writesCancelled;
		private boolean outputProgressObserved;
		private long totalWriteNanos;
		private long maxWriteNanos;
		private long lastWriteNanos;

		StreamLifecycle(BlockingStream nativeStream, Runnable release) {
			this.nativeStream = nativeStream;
			this.release = release;
		}

		void start() {
			if (!beginOperation()) throw new IllegalStateException("PortAudio stream is closing");
			try {
				nativeStream.start();
			} catch (RuntimeException | Error e) {
				close();
				throw e;
			} finally {
				endOperation();
			}
		}

		boolean write(float[] buffer, int frames) {
			return writeOutcome(buffer, frames) != AudioDiagnostics.CANCELLED;
		}

		private int writeOutcome(float[] buffer, int frames) {
			if (!beginOperation()) return AudioDiagnostics.CANCELLED;
			try { return writeOpenStream(buffer, frames); }
			finally { endOperation(); }
		}

		private int writeOpenStream(float[] buffer, int frames) {
			long attempt = ++writeAttempts;
			int availableBefore = -1;
			int available = -1;
			boolean completed = false;
			boolean cancelled = false;
			boolean timedOut = false;
			boolean transitioned = false;
			long started = System.nanoTime();
			boolean startup = !outputProgressObserved;
			long nativeStarted = 0;
			long waitNanos = 0;
			try {
				boolean waited = false;
				// Only startup polls for space. Steady-state timing belongs to PortAudio.
				while (startup) {
					if (abortAttempted || closed || Thread.currentThread().isInterrupted()) {
						writesCancelled++;
						cancelled = true;
						return AudioDiagnostics.CANCELLED;
					}
					available = nativeStream.getWriteAvailable();
					if (availableBefore < 0) availableBefore = available;
					if (available < 0) {
						throw new IllegalStateException("PortAudio getWriteAvailable failed : result=" + available);
					}
					if (available >= frames) break;
					long remaining = STARTUP_WAIT_NANOS - (System.nanoTime() - started);
					if (remaining <= 0) {
						throw new IllegalStateException("PortAudio write availability timed out : frames=" + frames
								+ ", available=" + available + ", startup=" + startup);
					}
					waited = true;
					LockSupport.parkNanos(Math.min(POLL_NANOS, remaining));
				}
				if (abortAttempted || closed || Thread.currentThread().isInterrupted()) {
					writesCancelled++;
					cancelled = true;
					return AudioDiagnostics.CANCELLED;
				}
				nativeStarted = System.nanoTime();
				waitNanos = startup ? nativeStarted - started : 0;
				final boolean underflow;
				try {
					// JPortAudio reports a preceding output underflow on an otherwise completed write.
					underflow = nativeStream.write(buffer, frames);
				} catch (RuntimeException | Error e) {
					if (abortAttempted || closed) {
						writesCancelled++;
						cancelled = true;
						return AudioDiagnostics.CANCELLED;
					}
					timedOut = isWriteTimeout(e);
					throw e;
				}
				writesCompleted++;
				completed = true;
				if (startup && waited) {
					outputProgressObserved = true;
					transitioned = true;
				}
				return underflow ? AudioDiagnostics.UNDERFLOW : AudioDiagnostics.RETURNED;
			} finally {
				long ended = System.nanoTime();
				lastWriteNanos = ended - started;
				if (nativeStarted == 0 && startup) waitNanos = lastWriteNanos;
				totalWriteNanos += lastWriteNanos;
				maxWriteNanos = Math.max(maxWriteNanos, lastWriteNanos);
				if (transitioned) {
					Logger.getGlobal().info("PortAudio startup complete : switching to native blocking writes");
				}
				if (attempt <= 4 || (!completed && !timedOut)) {
					Logger.getGlobal().info("PortAudio write : attempt=" + attempt + ", frames=" + frames
							+ ", mode=" + (startup ? "STARTUP" : "NATIVE_BLOCKING")
							+ ", availableBefore=" + availableBefore + ", availableAtWrite=" + available
							+ ", waitMs=" + waitNanos / 1_000_000.0
							+ ", nativeWriteMs=" + (nativeStarted == 0 ? 0 : ended - nativeStarted) / 1_000_000.0
							+ ", durationMs=" + lastWriteNanos / 1_000_000.0
							+ ", completed=" + completed + ", cancelled=" + cancelled);
				}
			}
		}

		record WriteStatistics(long attempts, long completed, long failed, long cancelled, long totalNanos, long maxNanos, long lastNanos) {
		}

		WriteStatistics getWriteStatistics() {
			return new WriteStatistics(writeAttempts, writesCompleted, writeAttempts - writesCompleted - writesCancelled, writesCancelled,
					totalWriteNanos, maxWriteNanos, lastWriteNanos);
		}

		void logInfo(int deviceId) {
			if (!beginOperation()) return;
			try {
				StreamInfo info = nativeStream.getInfo();
				if (info == null) {
					Logger.getGlobal().warning("PortAudio stream info unavailable : device=" + deviceId);
					return;
				}
				Logger.getGlobal().info("PortAudio stream info : device=" + deviceId
						+ ", outputLatencySeconds=" + info.outputLatency
						+ ", outputLatencyMs=" + info.outputLatency * 1000.0
						+ ", sampleRate=" + info.sampleRate);
			} catch (RuntimeException | LinkageError e) {
				Logger.getGlobal().log(java.util.logging.Level.WARNING,
						"PortAudio stream info retrieval failed : device=" + deviceId, e);
			} finally {
				endOperation();
			}
		}

		void run(Runnable mixerLoop) {
			try {
				mixerLoop.run();
			} finally {
				close();
			}
		}

		void abort() {
			synchronized (this) {
				if (closed || abortAttempted) return;
				abortAttempted = true;
				activeOperations++;
			}
			try {
				boolean stopped = false;
				try {
					stopped = nativeStream.isStopped();
				} catch (Throwable e) {
					Logger.getGlobal().fine("PortAudio stream status unavailable : " + e.getMessage());
				}
				try {
					if (!stopped) {
						nativeStream.abort();
					}
				} catch (Throwable e) {
					Logger.getGlobal().log(java.util.logging.Level.WARNING, "PortAudio stream abort failed", e);
				}
			} finally {
				endOperation();
			}
		}

		void close() {
			synchronized (this) {
				if (closed) return;
				closeRequested = true;
			}
			abort();
			finishCloseIfIdle();
		}

		private synchronized boolean beginOperation() {
			if (closed || closeRequested || abortAttempted) return false;
			activeOperations++;
			return true;
		}

		private void endOperation() {
			synchronized (this) { activeOperations--; }
			finishCloseIfIdle();
		}

		private void finishCloseIfIdle() {
			synchronized (this) {
				if (!closeRequested || !abortAttempted || closed || activeOperations != 0) return;
				closed = true;
			}
			// Abort may unblock a native write, but close/terminate must wait for its return.
			try {
				nativeStream.close();
			} catch (Throwable e) {
				Logger.getGlobal().log(java.util.logging.Level.WARNING, "PortAudio stream close failed", e);
			} finally {
				try {
					release.run();
				} catch (Throwable e) {
					Logger.getGlobal().log(java.util.logging.Level.WARNING, "PortAudio terminate failed", e);
				} finally {
					Logger.getGlobal().info("PortAudio write summary : attempts=" + writeAttempts
							+ ", completed=" + writesCompleted + ", failed=" + (writeAttempts - writesCompleted - writesCancelled)
							+ ", cancelled=" + writesCancelled
							+ ", totalMs=" + totalWriteNanos / 1_000_000.0
							+ ", maxMs=" + maxWriteNanos / 1_000_000.0
							+ ", lastMs=" + lastWriteNanos / 1_000_000.0);
				}
			}
		}
	}

	record StreamOpenResult(BlockingStream stream, int deviceId, DeviceInfo deviceInfo, int sampleRate, int framesPerBuffer) {
	}

	private static int getDeviceId(AudioConfig config, DeviceInfo[] devices) {
		String driverName = config.getDriverName();
		if(driverName != null && !driverName.isEmpty()) {
			for(int i = 0;i < devices.length;i++) {
				if(driverName.equals(getDeviceDisplayName(devices[i])) && devices[i].maxOutputChannels > 0) {
					return i;
				}
			}
			int legacyDevice = getLegacyDeviceId(driverName, devices);
			if(legacyDevice >= 0) {
				return legacyDevice;
			}
		}

		int defaultDevice = getDefaultOutputDeviceId(devices);
		if(defaultDevice >= 0) {
			return defaultDevice;
		}
		return getFirstOutputDevice(devices);
	}

	public static String getDefaultOutputDeviceDisplayName(DeviceInfo[] devices) {
		int deviceId = getDefaultOutputDeviceId(devices);
		return deviceId >= 0 ? getDeviceDisplayName(devices[deviceId]) : getDeviceDisplayName(devices[getFirstOutputDevice(devices)]);
	}

	private static int getDefaultOutputDeviceId(DeviceInfo[] devices) {
		if(isLinux()) {
			int preferredAlsa = getPreferredAlsaOutputDevice(devices);
			if(preferredAlsa >= 0) {
				return preferredAlsa;
			}
			int alsaDefault = getAlsaDefaultOutputDevice(devices);
			if(alsaDefault >= 0) {
				return alsaDefault;
			}
		} else if(isMacOS()) {
			int coreAudioDefault = getCoreAudioDefaultOutputDevice(devices);
			if(coreAudioDefault >= 0) {
				return coreAudioDefault;
			}
		}

		int defaultOutput = PortAudio.getDefaultOutputDevice();
		if(defaultOutput >= 0 && defaultOutput < devices.length && devices[defaultOutput].maxOutputChannels > 0) {
			return defaultOutput;
		}
		return -1;
	}

	private static int getLegacyDeviceId(String driverName, DeviceInfo[] devices) {
		int firstMatch = -1;
		for(int i = 0;i < devices.length;i++) {
			if(driverName.equals(devices[i].name) && devices[i].maxOutputChannels > 0) {
				if(isLinux() && isAlsaDevice(devices[i])) {
					return i;
				}
				if(isMacOS() && isCoreAudioDevice(devices[i])) {
					return i;
				}
				if(firstMatch < 0) {
					firstMatch = i;
				}
			}
		}
		return firstMatch;
	}

	private StreamOpenResult openStreamWithFallback(AudioConfig audioConfig, DeviceInfo[] devices, int preferredDeviceId, int framesPerBuffer, int flags) {
		RuntimeException lastError = null;
		for(int deviceId : getOutputDeviceCandidates(preferredDeviceId, devices)) {
			DeviceInfo deviceInfo = devices[deviceId];
			int effectiveFrames = adjustAsioBufferSize(deviceId, framesPerBuffer, getAsioBufferSizes(deviceId, deviceInfo));
			for(int sampleRate : getSampleRateCandidates(audioConfig, deviceInfo)) {
				setSampleRate(sampleRate);
				logSelectedDevice(deviceId, deviceInfo);
				StreamParameters streamParameters = createOutputStreamParameters(deviceId, deviceInfo, effectiveFrames);
				try {
					BlockingStream openedStream = openStream(streamParameters, deviceInfo, effectiveFrames, flags);
					if(deviceId != preferredDeviceId) {
						Logger.getGlobal().info("PortAudio fallback output device selected"
								+ " : requestedDevice=" + preferredDeviceId
								+ ", fallbackDevice=" + deviceId
								+ ", fallbackName=" + deviceInfo.name
								+ ", sampleRate=" + sampleRate);
					}
					return new StreamOpenResult(openedStream, deviceId, deviceInfo, sampleRate, effectiveFrames);
				} catch(RuntimeException e) {
					lastError = e;
					Logger.getGlobal().warning("PortAudio output device open failed"
							+ " : device=" + deviceId
							+ ", name=" + deviceInfo.name
							+ ", sampleRate=" + sampleRate
							+ ", message=" + e.getMessage());
				}
			}
		}
		throw lastError != null ? lastError : new RuntimeException("PortAudio output device is not available");
	}

	private StreamParameters createOutputStreamParameters(int deviceId, DeviceInfo deviceInfo, int framesPerBuffer) {
		StreamParameters streamParameters = new StreamParameters();
		streamParameters.channelCount = channels;
		streamParameters.device = deviceId;
		streamParameters.sampleFormat = PortAudio.FORMAT_FLOAT_32;
		streamParameters.suggestedLatency = getSuggestedLatency(deviceInfo, framesPerBuffer);
		return streamParameters;
	}

	private static int[] getOutputDeviceCandidates(int preferredDeviceId, DeviceInfo[] devices) {
		LinkedHashSet<Integer> candidates = new LinkedHashSet<>();
		addOutputDeviceCandidate(candidates, preferredDeviceId, devices);

		if(isLinux()) {
			addOutputDeviceCandidate(candidates, getPreferredAlsaOutputDevice(devices), devices);
		}
		addOutputDeviceCandidate(candidates, getDefaultOutputDeviceId(devices), devices);

		if(isLinux()) {
			for(int i = 0;i < devices.length;i++) {
				if(isPreferredAlsaOutputDevice(devices[i])) {
					addOutputDeviceCandidate(candidates, i, devices);
				}
			}
		}
		return candidates.stream().mapToInt(Integer::intValue).toArray();
	}

	private static void addOutputDeviceCandidate(Set<Integer> candidates, int deviceId, DeviceInfo[] devices) {
		if(deviceId >= 0 && deviceId < devices.length && devices[deviceId].maxOutputChannels > 0) {
			candidates.add(deviceId);
		}
	}

	private static int[] getSampleRateCandidates(AudioConfig audioConfig, DeviceInfo deviceInfo) {
		LinkedHashSet<Integer> sampleRates = new LinkedHashSet<>();
		if(audioConfig.getSampleRate() > 0) {
			sampleRates.add(audioConfig.getSampleRate());
		}
		if(deviceInfo.defaultSampleRate > 0) {
			sampleRates.add((int)deviceInfo.defaultSampleRate);
		}
		if(isLinux()) {
			sampleRates.add(48000);
			sampleRates.add(44100);
		}
		return sampleRates.stream().mapToInt(Integer::intValue).toArray();
	}

	private BlockingStream openStream(StreamParameters streamParameters, DeviceInfo deviceInfo, int framesPerBuffer, int flags) {
		logStreamOpen(streamParameters, framesPerBuffer, flags, "primary");
		try {
			logFormatSupport(streamParameters, framesPerBuffer);
			return PortAudio.openStream( null, streamParameters, getSampleRate(), framesPerBuffer, flags );
		} catch(RuntimeException e) {
			Logger.getGlobal().warning("PortAudio primary openStream failed : " + e.getMessage());
		}

		StreamParameters highLatencyParameters = copyParameters(streamParameters);
		highLatencyParameters.suggestedLatency = deviceInfo.defaultHighOutputLatency > 0
				? deviceInfo.defaultHighOutputLatency
				: Math.max(streamParameters.suggestedLatency, 0.05);
		logStreamOpen(highLatencyParameters, framesPerBuffer, flags, "high-latency fallback");
		try {
			logFormatSupport(highLatencyParameters, framesPerBuffer);
			return PortAudio.openStream(null, highLatencyParameters, getSampleRate(), framesPerBuffer, flags);
		} catch(RuntimeException e) {
			Logger.getGlobal().warning("PortAudio high-latency fallback openStream failed : " + e.getMessage());
		}

		StreamParameters unspecifiedBufferParameters = copyParameters(highLatencyParameters);
		int unspecifiedFramesPerBuffer = 0;
		logStreamOpen(unspecifiedBufferParameters, unspecifiedFramesPerBuffer, flags, "unspecified-buffer fallback");
		logFormatSupport(unspecifiedBufferParameters, unspecifiedFramesPerBuffer);
		return PortAudio.openStream(null, unspecifiedBufferParameters, getSampleRate(), unspecifiedFramesPerBuffer, flags);
	}

	private double getSuggestedLatency(DeviceInfo deviceInfo, int framesPerBuffer) {
		double bufferLatency = ((double)framesPerBuffer) / getSampleRate();
		if(isLowLatencyHostApiDevice(deviceInfo) && deviceInfo.defaultLowOutputLatency > 0) {
			return Math.min(bufferLatency, deviceInfo.defaultLowOutputLatency);
		}
		return bufferLatency;
	}

	private static StreamParameters copyParameters(StreamParameters source) {
		StreamParameters copy = new StreamParameters();
		copy.device = source.device;
		copy.channelCount = source.channelCount;
		copy.sampleFormat = source.sampleFormat;
		copy.suggestedLatency = source.suggestedLatency;
		return copy;
	}

	private void logFormatSupport(StreamParameters streamParameters, int framesPerBuffer) {
		try {
			int result = PortAudio.isFormatSupported(null, streamParameters, getSampleRate());
			Logger.getGlobal().info("PortAudio format support"
					+ " : result=" + result
					+ ", device=" + streamParameters.device
					+ ", channels=" + streamParameters.channelCount
					+ ", sampleRate=" + getSampleRate()
					+ ", framesPerBuffer=" + framesPerBuffer
					+ ", suggestedLatency=" + streamParameters.suggestedLatency);
		} catch(Throwable e) {
			Logger.getGlobal().warning("PortAudio format support check failed : " + e.getMessage());
		}
	}

	private void logStreamOpen(StreamParameters streamParameters, int framesPerBuffer, int flags, String label) {
		Logger.getGlobal().info("PortAudio openStream " + label
				+ " : device=" + streamParameters.device
				+ ", channels=" + streamParameters.channelCount
				+ ", sampleFormat=" + streamParameters.sampleFormat
				+ ", sampleRate=" + getSampleRate()
				+ ", framesPerBuffer=" + framesPerBuffer
				+ ", suggestedLatency=" + streamParameters.suggestedLatency
				+ ", flags=" + flags);
	}

	private static int getCoreAudioDefaultOutputDevice(DeviceInfo[] devices) {
		try {
			int coreAudioIndex = PortAudio.hostApiTypeIdToHostApiIndex(PortAudio.HOST_API_TYPE_COREAUDIO);
			if(coreAudioIndex >= 0) {
				HostApiInfo coreAudio = PortAudio.getHostApiInfo(coreAudioIndex);
				if(coreAudio.defaultOutputDevice >= 0 && coreAudio.defaultOutputDevice < devices.length
						&& devices[coreAudio.defaultOutputDevice].maxOutputChannels > 0) {
					return coreAudio.defaultOutputDevice;
				}
			}
		} catch(Throwable e) {
			Logger.getGlobal().fine("Core Audio default output device is unavailable : " + e.getMessage());
		}

		for(int i = 0;i < devices.length;i++) {
			if(devices[i].maxOutputChannels > 0 && isCoreAudioDevice(devices[i])) {
				return i;
			}
		}
		return -1;
	}

	private static int getAlsaDefaultOutputDevice(DeviceInfo[] devices) {
		try {
			int alsaIndex = PortAudio.hostApiTypeIdToHostApiIndex(PortAudio.HOST_API_TYPE_ALSA);
			if(alsaIndex >= 0) {
				HostApiInfo alsa = PortAudio.getHostApiInfo(alsaIndex);
				if(alsa.defaultOutputDevice >= 0 && alsa.defaultOutputDevice < devices.length
						&& devices[alsa.defaultOutputDevice].maxOutputChannels > 0) {
					return alsa.defaultOutputDevice;
				}
			}
		} catch(Throwable e) {
			Logger.getGlobal().fine("ALSA default output device is unavailable : " + e.getMessage());
		}

		for(int i = 0;i < devices.length;i++) {
			if(devices[i].maxOutputChannels > 0 && isAlsaDevice(devices[i])) {
				return i;
			}
		}
		return -1;
	}

	private static int getPreferredAlsaOutputDevice(DeviceInfo[] devices) {
		int fallback = -1;
		for(int i = 0;i < devices.length;i++) {
			DeviceInfo device = devices[i];
			if(device.maxOutputChannels <= 0 || !isAlsaDevice(device)) {
				continue;
			}
			String name = device.name != null ? device.name.toLowerCase(Locale.ROOT) : "";
			if(name.equals("default")) {
				return i;
			}
			if(isPreferredAlsaOutputDevice(device) && fallback < 0) {
				fallback = i;
			}
		}
		return fallback;
	}

	private static boolean isPreferredAlsaOutputDevice(DeviceInfo deviceInfo) {
		if(deviceInfo.maxOutputChannels <= 0 || !isAlsaDevice(deviceInfo)) {
			return false;
		}
		String name = deviceInfo.name != null ? deviceInfo.name.toLowerCase(Locale.ROOT) : "";
		return name.equals("default")
				|| name.contains("pipewire")
				|| name.contains("pulse")
				|| name.contains("plug")
				|| name.contains("dmix");
	}

	private static int getFirstOutputDevice(DeviceInfo[] devices) {
		for(int i = 0;i < devices.length;i++) {
			if(devices[i].maxOutputChannels > 0) {
				return i;
			}
		}
		throw new RuntimeException("PortAudio output device is not found");
	}

	private static boolean isCoreAudioDevice(DeviceInfo deviceInfo) {
		return getHostApiType(deviceInfo) == PortAudio.HOST_API_TYPE_COREAUDIO;
	}

	private static boolean isAlsaDevice(DeviceInfo deviceInfo) {
		return getHostApiType(deviceInfo) == PortAudio.HOST_API_TYPE_ALSA;
	}

	private static boolean isCoreAudioLowLatency(DeviceInfo deviceInfo) {
		return isMacOS() && isCoreAudioDevice(deviceInfo);
	}

	private static boolean isAlsaLowLatency(DeviceInfo deviceInfo) {
		return isLinux() && isAlsaDevice(deviceInfo);
	}

	private static boolean isLowLatencyHostApiDevice(DeviceInfo deviceInfo) {
		return isCoreAudioLowLatency(deviceInfo) || isAlsaLowLatency(deviceInfo);
	}

	private static boolean isMacOS() {
		return getOSName().contains("mac");
	}

	private static boolean isLinux() {
		return getOSName().contains("linux");
	}

	private static String getOSName() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
	}

	private static int getHostApiType(DeviceInfo deviceInfo) {
		try {
			return PortAudio.getHostApiInfo(deviceInfo.hostApi).type;
		} catch(Throwable e) {
			return -1;
		}
	}

	private static String getHostApiName(DeviceInfo deviceInfo) {
		try {
			return PortAudio.getHostApiInfo(deviceInfo.hostApi).name;
		} catch(Throwable e) {
			Logger.getGlobal().fine("PortAudio host API information is unavailable : " + e.getMessage());
			return "unknown";
		}
	}

	public static String getDeviceDisplayName(DeviceInfo deviceInfo) {
		return getHostApiName(deviceInfo) + " : " + deviceInfo.name;
	}

	private static void logSelectedDevice(int deviceId, DeviceInfo deviceInfo) {
		String hostApiName = "unknown";
		int hostApiType = -1;
		try {
			hostApiName = getHostApiName(deviceInfo);
			hostApiType = getHostApiType(deviceInfo);
		} catch(Throwable e) {
			Logger.getGlobal().fine("PortAudio host API information is unavailable : " + e.getMessage());
		}

		boolean coreAudio = hostApiType == PortAudio.HOST_API_TYPE_COREAUDIO;
		boolean alsa = hostApiType == PortAudio.HOST_API_TYPE_ALSA;
		Logger.getGlobal().info("PortAudio output device selected"
				+ " : id=" + deviceId
				+ ", name=" + deviceInfo.name
				+ ", hostApi=" + hostApiName
				+ ", coreAudio=" + coreAudio
				+ ", alsa=" + alsa
				+ ", lowLatencyMode=" + isLowLatencyHostApiDevice(deviceInfo)
				+ ", defaultLowOutputLatency=" + deviceInfo.defaultLowOutputLatency
				+ ", defaultHighOutputLatency=" + deviceInfo.defaultHighOutputLatency
				+ ", defaultSampleRate=" + deviceInfo.defaultSampleRate);
	}

	private static void logDevices(DeviceInfo[] devices) {
		for(int i = 0;i < devices.length;i++) {
			DeviceInfo device = devices[i];
			String hostApiName = "unknown";
			int hostApiType = -1;
			try {
				hostApiName = getHostApiName(device);
				hostApiType = getHostApiType(device);
			} catch(Throwable e) {
				Logger.getGlobal().fine("PortAudio host API information is unavailable : " + e.getMessage());
			}
			Logger.getGlobal().info("PortAudio device"
					+ " : id=" + i
					+ ", name=" + device.name
					+ ", hostApi=" + hostApiName
					+ ", coreAudio=" + (hostApiType == PortAudio.HOST_API_TYPE_COREAUDIO)
					+ ", alsa=" + (hostApiType == PortAudio.HOST_API_TYPE_ALSA)
					+ ", maxInputChannels=" + device.maxInputChannels
					+ ", maxOutputChannels=" + device.maxOutputChannels
					+ ", defaultLowOutputLatency=" + device.defaultLowOutputLatency
					+ ", defaultHighOutputLatency=" + device.defaultHighOutputLatency
					+ ", defaultSampleRate=" + device.defaultSampleRate);
		}
	}

	@Override
	protected PCM getKeySound(Path p) {
		return PCM.load(p.toString(), this);
	}

	@Override
	protected PCM getKeySound(SongResource resource) {
		return PCM.load(resource, this);
	}

	@Override
	protected PCM getKeySound(PCM pcm) {
		return pcm;
	}

	private boolean isAudioOutputUnavailable() {
		return stop || disposed || (wasapiBackend != null && !audioOutputReady);
	}

	@Override
	protected void play(PCM pcm, int channel, float volume, float pitch, AudioBus bus) {
		if (isAudioOutputUnavailable()) return;
		put(pcm, channel, volume, pitch, false, bus);
	}

	@Override
	protected void playReplacing(PCM pcm, int channel, float volume, float pitch, AudioBus bus) {
		if (isAudioOutputUnavailable()) return;
		inputs.replace(pcm, channel, volume, pitch, false, bus);
	}

	@Override
	protected void play(AudioElement<PCM> id, float volume, boolean loop) {
		if (isAudioOutputUnavailable()) {
			if (id != null) id.id = -1;
			return;
		}
		id.id = put(id.audio, -1, volume, 1.0f, loop, AudioBus.SYSTEM);
	}

	@Override
	protected void playMonophonic(AudioElement<PCM> id, float volume, boolean loop) {
		if (isAudioOutputUnavailable() || id == null || id.audio == null) return;
		id.id = inputs.replace(id.audio, -1, volume, 1.0f, loop, AudioBus.SYSTEM);
	}

	@Override
	protected void setVolume(AudioElement<PCM> id, float volume) {
		inputs.setVolume(id.id, volume);
	}

	@Override
	protected void disposeKeySound(PCM pcm) {
	}

	private long put(PCM pcm, int channel, float volume, float pitch, boolean loop, AudioBus bus) {
		if (isAudioOutputUnavailable()) return -1;
		return inputs.put(pcm, channel, volume, pitch, loop, bus);
	}

	@Override
	public boolean isEqualizerSupported() {
		return true;
	}

	@Override
	public void setEqualizer(EqualizerSettings settings) {
		inputs.setMasterEqualizer(settings);
	}

	@Override
	public EqualizerSettings getEqualizer() {
		return inputs.getMasterEqualizer();
	}

	@Override
	public boolean isEffectSupported() {
		return true;
	}

	@Override
	public void setEffects(EffectSettings settings) {
		inputs.setEffects(settings);
	}

	@Override
	public EffectSettings getEffects() {
		return inputs.getEffects();
	}

	@Override
	protected boolean isPlaying(PCM id) {
		return inputs.isPlaying(id);
	}

	@Override
	protected void stop(PCM id) {
		inputs.stop(id);
	}

	@Override
	protected void stop(PCM id, int channel) {
		inputs.stop(id, channel);
	}

	@Override
	protected void setVolume(PCM id, int channel, float volume) {
		inputs.setVolume(id, channel, volume);
	}

	public void run() {
		if (stream == null) return;
		try {
			stream.run(this::runMixer);
		} catch (Throwable e) {
			Logger.getGlobal().log(java.util.logging.Level.WARNING, "PortAudio mixer failed", e);
		} finally {
			stop = true;
			inputs.close();
			AudioDiagnostics diag = diagnostics;
			if (diag != null) diag.close();
		}
	}

	private void runMixer() {
		final int frames = buffer.length / 2;
		final long bufferDurationNanos = TimeUnit.SECONDS.toNanos(1) * frames / getSampleRate();
		int consecutiveTimeouts = 0;
		while(!stop) {
			long started = diagnostics != null ? System.nanoTime() : 0;
			final float gpitch = getGlobalPitch();
			inputs.mix(buffer, frames, gpitch, getSampleRate());
			// Keep final safety clamp before integer host formats wrap (#903) behind the mixer output limiter.
			for (int i = 0; i < buffer.length; i++) {
				buffer[i] = clampSample(buffer[i]);
			}

			long writeStarted = System.nanoTime();
			int outcome = AudioDiagnostics.FAILED;
			try {
				StreamLifecycle currentStream = stream;
				if(currentStream == null) {
					outcome = AudioDiagnostics.CANCELLED;
					stop = true;
					break;
				}
				outcome = currentStream.writeOutcome(buffer, frames);
				if (outcome == AudioDiagnostics.CANCELLED) {
					stop = true;
					break;
				}
				if (consecutiveTimeouts > 0) {
					Logger.getGlobal().info("PortAudio stream write recovered after " + consecutiveTimeouts + " timeout(s)");
					consecutiveTimeouts = 0;
				}
			} catch(Throwable e) {
				if (!stop && isWriteTimeout(e)) {
					outcome = AudioDiagnostics.TIMEOUT;
					if (++consecutiveTimeouts == 1) {
						Logger.getGlobal().warning("PortAudio stream write timed out; continuing on the same stream");
					}
					// Move on to the next buffer, paced even when the native write returns immediately.
					long remaining = bufferDurationNanos - (System.nanoTime() - writeStarted);
					if (remaining > 0) LockSupport.parkNanos(remaining);
					continue;
				}
				if(!stop) {
					Logger.getGlobal().log(java.util.logging.Level.WARNING, "PortAudio stream write failed : " + e.getMessage(), e);
				}
				stop = true;
				break;
			} finally {
				if (diagnostics != null) diagnostics.stream(started, writeStarted, System.nanoTime(), frames,
						outcome, gpitch, getTimeStretchRate());
			}
			
		}
	}		

	public void dispose() {
		stop = true;
		if (wasapiEngine != null || wasapiBackend != null) {
			WindowsWasapiEngine activeEngine;
			WindowsWasapiEngine openingEngine;
			Thread reconnectThread;
			synchronized (wasapiLifecycleLock) {
				stop = true;
				disposed = true;
				audioOutputReady = false;
				wasapiReconnecting = false;
				wasapiGeneration++;
				if (diagnostics != null) {
					pendingCloseDiagnostics.add(diagnostics);
					diagnostics = null;
				}
				wasapiLifecycleLock.notifyAll();
				activeEngine = wasapiEngine;
				openingEngine = wasapiOpeningEngine;
				reconnectThread = wasapiReconnectThread;
			}
			if (reconnectThread != null && reconnectThread != Thread.currentThread()) {
				reconnectThread.interrupt();
			}
			if (openingEngine != null) {
				openingEngine.armDeferredExitHook();
				openingEngine.dispose();
			}
			if (activeEngine != null && activeEngine != openingEngine) {
				activeEngine.armDeferredExitHook();
				activeEngine.dispose();
			}
			if (reconnectThread != null && reconnectThread != Thread.currentThread()) {
				long joinWait = wasapiJoinTimeoutMs > 0L ? wasapiJoinTimeoutMs : 2000L;
				boolean interrupted = false;
				try {
					reconnectThread.join(joinWait);
				} catch (InterruptedException e) {
					interrupted = true;
				} finally {
					if (interrupted) Thread.currentThread().interrupt();
				}
			}
			WindowsWasapiEngine lateActive;
			WindowsWasapiEngine lateOpening;
			synchronized (wasapiLifecycleLock) {
				lateActive = wasapiEngine;
				lateOpening = wasapiOpeningEngine;
				if (diagnostics != null) {
					pendingCloseDiagnostics.add(diagnostics);
					diagnostics = null;
				}
			}
			if (lateOpening != null && lateOpening != openingEngine && lateOpening != activeEngine) {
				lateOpening.armDeferredExitHook();
				lateOpening.dispose();
			}
			if (lateActive != null && lateActive != activeEngine && lateActive != openingEngine && lateActive != lateOpening) {
				lateActive.armDeferredExitHook();
				lateActive.dispose();
			}
			completeDisposedCleanupIfReady();
			super.dispose();
			return;
		}
		disposed = true;
		StreamLifecycle currentStream = stream;
		if(currentStream != null) {
			currentStream.abort();
			try {
				if(mixer != null && mixer.isAlive() && mixer != Thread.currentThread()) {
					mixer.join(2000);
				}
			} catch(InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			if (!mixer.isAlive()) {
				currentStream.close();
			} else {
				Logger.getGlobal().warning("PortAudio mixer is still stopping; stream cleanup deferred until it exits");
			}
		}
		super.dispose();
	}
}
