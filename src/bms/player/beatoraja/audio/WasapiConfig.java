package bms.player.beatoraja.audio;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Pure configuration, period alignment, sample-rate selection, and endpoint-identity matching
 * rules for optional Windows native WASAPI low-latency playback (Phase 3A).
 */
public final class WasapiConfig {
    public static final String MODE_PROPERTY = "beatoraja.wasapiMode";
    public static final String BUFFER_FRAMES_PROPERTY = "beatoraja.wasapiBufferFrames";
    public static final String AUTO_RECONNECT_PROPERTY = "beatoraja.wasapiAutoReconnect";
    public static final int MAX_BUFFER_FRAMES = 4096;

    static final String PORTAUDIO_WASAPI_PREFIX = "Windows WASAPI : ";

    public enum Mode {
        OFF,
        EXCLUSIVE,
        SHARED_LOWLATENCY;

        public static Mode parse(String value) {
            if (value == null || value.isBlank()) return OFF;
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "exclusive", "excl" -> EXCLUSIVE;
                case "shared-lowlatency", "shared_lowlatency", "shared-low", "shared" -> SHARED_LOWLATENCY;
                case "off", "false", "disabled", "portaudio" -> OFF;
                default -> OFF;
            };
        }
    }

    public record EndpointInfo(String id, String friendlyName, boolean isDefault) { }

    public enum MatchStatus {
        MATCHED,
        NON_WASAPI_HOST_API,
        AMBIGUOUS_NAME,
        NOT_FOUND,
        NO_DEFAULT_ENDPOINT
    }

    public record EndpointMatch(MatchStatus status, EndpointInfo endpoint, String detail) { }

    private final Mode mode;
    private final int requestedBufferFrames;
    private final boolean autoReconnect;

    public WasapiConfig(Mode mode, int requestedBufferFrames) {
        this(mode, requestedBufferFrames, true);
    }

    public WasapiConfig(Mode mode, int requestedBufferFrames, boolean autoReconnect) {
        this.mode = mode != null ? mode : Mode.OFF;
        this.requestedBufferFrames = Math.max(0, Math.min(MAX_BUFFER_FRAMES, requestedBufferFrames));
        this.autoReconnect = autoReconnect;
    }

    public static WasapiConfig fromSystemProperties() {
        Mode mode = Mode.parse(System.getProperty(MODE_PROPERTY));
        int frames = 0;
        String rawFrames = System.getProperty(BUFFER_FRAMES_PROPERTY);
        if (rawFrames != null && !rawFrames.isBlank()) {
            try {
                frames = Integer.parseInt(rawFrames.trim());
            } catch (NumberFormatException ignored) {
                frames = 0;
            }
        }
        boolean autoReconnect = parseAutoReconnect(System.getProperty(AUTO_RECONNECT_PROPERTY));
        return new WasapiConfig(mode, frames, autoReconnect);
    }

    private static boolean parseAutoReconnect(String value) {
        if (value == null || value.isBlank()) return true;
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "false", "0", "off" -> false;
            default -> true;
        };
    }

    public Mode mode() {
        return mode;
    }

    public int requestedBufferFrames() {
        return requestedBufferFrames;
    }

    public boolean isAutoReconnect() {
        return autoReconnect;
    }

    public boolean isEnabled() {
        return mode != Mode.OFF;
    }

    /**
     * Checks whether a configured PortAudio driverName explicitly targets a non-WASAPI host API
     * (such as "ASIO : ..."). Such configurations must bypass native WASAPI untouched.
     */
    public static boolean isExplicitNonWasapiHostApi(String driverName) {
        if (driverName == null || driverName.isBlank()) return false;
        int sep = driverName.indexOf(" : ");
        if (sep <= 0) return false;
        String hostApi = driverName.substring(0, sep).trim();
        return !hostApi.equalsIgnoreCase("Windows WASAPI");
    }

    /**
     * Matches AudioConfig.driverName against enumerated active Windows WASAPI render endpoints,
     * fixing the resolved device by immutable endpoint ID.
     *
     * Rules:
     * - Blank driverName selects the OS default console render endpoint.
     * - Non-WASAPI host API prefix (e.g. "ASIO : ...") returns NON_WASAPI_HOST_API (skip WASAPI).
     * - Explicit WASAPI or legacy name requires a unique exact friendlyName match; 0 matches
     *   returns NOT_FOUND and >1 matches returns AMBIGUOUS_NAME (never silently switching speakers).
     */
    public static EndpointMatch matchEndpoint(String configDriverName, List<EndpointInfo> endpoints) {
        if (isExplicitNonWasapiHostApi(configDriverName)) {
            return new EndpointMatch(MatchStatus.NON_WASAPI_HOST_API, null,
                    "Configured device uses non-WASAPI host API: " + configDriverName);
        }
        if (endpoints == null || endpoints.isEmpty()) {
            return new EndpointMatch(MatchStatus.NOT_FOUND, null, "No active WASAPI render endpoints found");
        }
        if (configDriverName == null || configDriverName.isBlank()) {
            for (EndpointInfo ep : endpoints) {
                if (ep.isDefault() && ep.id() != null && !ep.id().isBlank()) {
                    return new EndpointMatch(MatchStatus.MATCHED, ep, "default console endpoint");
                }
            }
            return new EndpointMatch(MatchStatus.NO_DEFAULT_ENDPOINT, null,
                    "No default WASAPI render endpoint available");
        }

        String targetName = configDriverName;
        if (configDriverName.regionMatches(true, 0, PORTAUDIO_WASAPI_PREFIX, 0, PORTAUDIO_WASAPI_PREFIX.length())) {
            targetName = configDriverName.substring(PORTAUDIO_WASAPI_PREFIX.length());
        }

        List<EndpointInfo> exactMatches = new ArrayList<>();
        for (EndpointInfo ep : endpoints) {
            if (targetName.equals(ep.friendlyName()) && ep.id() != null && !ep.id().isBlank()) {
                exactMatches.add(ep);
            }
        }
        if (exactMatches.size() == 1) {
            return new EndpointMatch(MatchStatus.MATCHED, exactMatches.get(0), "exact friendlyName match");
        }
        if (exactMatches.size() > 1) {
            return new EndpointMatch(MatchStatus.AMBIGUOUS_NAME, null,
                    "Ambiguous WASAPI friendlyName (" + exactMatches.size() + " endpoints match '" + targetName + "')");
        }
        return new EndpointMatch(MatchStatus.NOT_FOUND, null,
                "Configured WASAPI endpoint not found by exact friendlyName: '" + targetName + "'");
    }

    /**
     * Strictly matches a previously locked endpoint by its immutable WASAPI endpoint ID only.
     * Never falls back to friendlyName, same-name different-ID endpoints, or the OS default endpoint.
     */
    public static EndpointMatch matchPinnedEndpoint(String pinnedEndpointId, List<EndpointInfo> endpoints) {
        if (pinnedEndpointId == null || pinnedEndpointId.isBlank()) {
            return new EndpointMatch(MatchStatus.NOT_FOUND, null, "Pinned WASAPI endpoint ID is blank");
        }
        if (endpoints == null || endpoints.isEmpty()) {
            return new EndpointMatch(MatchStatus.NOT_FOUND, null, "No active WASAPI render endpoints found");
        }
        for (EndpointInfo ep : endpoints) {
            if (ep != null && pinnedEndpointId.equals(ep.id())) {
                return new EndpointMatch(MatchStatus.MATCHED, ep, "exact pinned endpoint ID match");
            }
        }
        return new EndpointMatch(MatchStatus.NOT_FOUND, null,
                "Pinned WASAPI endpoint ID not found: " + pinnedEndpointId);
    }

    /**
     * Selects a valid shared-mode engine period for IAudioClient3::InitializeSharedAudioStream.
     * Microsoft contract: period must lie in [minPeriod, maxPeriod] and be an exact multiple of
     * fundamentalPeriod. Returns -1 if device period parameters are invalid or incompatible.
     */
    public static int selectSharedEnginePeriod(int requestedFrames, int defaultPeriod,
            int fundamentalPeriod, int minPeriod, int maxPeriod) {
        if (fundamentalPeriod <= 0 || minPeriod <= 0 || maxPeriod < minPeriod) {
            return -1;
        }
        // Validate there is at least one fundamental multiple inside [minPeriod, maxPeriod].
        int firstValid = ceilMultiple(minPeriod, fundamentalPeriod);
        if (firstValid > maxPeriod) {
            return -1;
        }
        if (requestedFrames <= 0) {
            return firstValid;
        }
        int clamped = Math.max(minPeriod, Math.min(maxPeriod, requestedFrames));
        int up = ceilMultiple(clamped, fundamentalPeriod);
        if (up <= maxPeriod) {
            return up;
        }
        int down = (clamped / fundamentalPeriod) * fundamentalPeriod;
        return down >= minPeriod ? down : firstValid;
    }

    private static int ceilMultiple(int value, int step) {
        int rem = value % step;
        return rem == 0 ? value : value + (step - rem);
    }

    /**
     * Computes requested Exclusive event-driven period/buffer duration in 100-nanosecond units
     * (REFERENCE_TIME), floored at the device's minimum period.
     */
    public static long selectExclusivePeriodHns(int requestedFrames, int sampleRate,
            long minDevicePeriodHns, long defaultDevicePeriodHns) {
        long floorHns = minDevicePeriodHns > 0L ? minDevicePeriodHns
                : (defaultDevicePeriodHns > 0L ? defaultDevicePeriodHns : 100_000L);
        if (requestedFrames <= 0 || sampleRate <= 0) {
            return floorHns;
        }
        long reqHns = Math.round(10_000_000.0 * requestedFrames / sampleRate);
        return Math.max(floorHns, reqHns);
    }

    /**
     * Converts an aligned frame count returned by IAudioClient::GetBufferSize() after
     * AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED into the exact 100ns REFERENCE_TIME expected on retry
     * per Microsoft's IAudioClient::Initialize documentation.
     */
    public static long alignedFramesToHns(int alignedFrames, int sampleRate) {
        if (alignedFrames <= 0 || sampleRate <= 0) return -1L;
        return (long) Math.floor((10_000_000.0 * alignedFrames / sampleRate) + 0.5);
    }

    /**
     * Builds ordered candidate sample rates for Exclusive negotiation:
     * configured rate (if >0), then endpoint mix/default rate (if >0), then 48000, then 44100.
     */
    public static int[] candidateSampleRates(int configuredSampleRate, int deviceDefaultSampleRate) {
        LinkedHashSet<Integer> rates = new LinkedHashSet<>();
        if (configuredSampleRate > 0) rates.add(configuredSampleRate);
        if (deviceDefaultSampleRate > 0) rates.add(deviceDefaultSampleRate);
        rates.add(48000);
        rates.add(44100);
        return rates.stream().mapToInt(Integer::intValue).toArray();
    }
}
