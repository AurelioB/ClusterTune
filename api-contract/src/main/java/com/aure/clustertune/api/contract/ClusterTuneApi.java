package com.aure.clustertune.api.contract;

/**
 * Public contract of ClusterTune's external API, version {@value #VERSION}.
 *
 * <p>Copy this file into a client, or depend on the {@code api-contract} module. It contains only
 * constants: names and values never change within an API version. Behaviour, argument JSON and
 * reply fields are documented in {@code docs/external-api.md}.
 *
 * <p>Entry points:
 * <ul>
 *   <li>Apps: {@code ContentResolver.call(Uri.parse(URI), method, arg, extras)} with a {@link Method}, optional
 *       {@link Extra} values, and a reply {@code Bundle} keyed by {@link Result}. No permission is declared: the
 *       first call from an app asks the user to allow it (like root managers do); the decision is remembered and
 *       can be changed in ClusterTune's Settings. Call from a worker thread: the first call can wait for the user.</li>
 *   <li>ADB shell: the same calls through {@code content call}, or {@link Shell} where firmware omits {@code content}.</li>
 *   <li>Automation apps (Tasker, MacroDroid, Automate): ClusterTune's action plugin, configured in the automation app.</li>
 * </ul>
 */
public final class ClusterTuneApi {
    private ClusterTuneApi() {}

    public static final int VERSION = 1;
    public static final String PACKAGE = "com.aure.clustertune";
    public static final String AUTHORITY = "com.aure.clustertune.api";
    public static final String URI = "content://" + AUTHORITY;

    /** CPU frequencies are integer kHz; GPU frequencies are integer Hz. */
    public static final String CPU_FREQUENCY_UNIT = "kHz";
    public static final String GPU_FREQUENCY_UNIT = "Hz";

    /** Paths under {@link #URI} for {@code ContentObserver}s; notifications carry no data. */
    public static final String PATH_STATE = "state";
    public static final String PATH_PROFILES = "profiles";
    public static final String PATH_APP_ASSIGNMENTS = "app_assignments";
    public static final String URI_STATE = URI + "/" + PATH_STATE;
    public static final String URI_PROFILES = URI + "/" + PATH_PROFILES;
    public static final String URI_APP_ASSIGNMENTS = URI + "/" + PATH_APP_ASSIGNMENTS;

    /** Provider {@code call} method names. */
    public static final class Method {
        private Method() {}
        public static final String GET_API_INFO = "get_api_info";
        public static final String LIST_PROFILES = "list_profiles";
        public static final String GET_CAPABILITIES = "get_capabilities";
        public static final String GET_CURRENT = "get_current";
        /** {@code arg}: a profile ID from {@link #LIST_PROFILES}, or its name or a unique start of a word in it. */
        public static final String APPLY_PROFILE = "apply_profile";
        /** {@code arg}: settings such as {@code cpu6.max=2.4GHz gpu.max=600} (MHz by default, snapped to supported steps) or a JSON settings object; a partial update to the saved normal settings. */
        public static final String SET_VALUES = "set_values";
        public static final String LIST_APP_ASSIGNMENTS = "list_app_assignments";
        /** {@code arg}: {@code PACKAGE PROFILE}, {@code PACKAGE SETTINGS...}, {@code PACKAGE autotune=FPS} or a JSON assignment object. */
        public static final String SET_APP_ASSIGNMENT = "set_app_assignment";
        /** {@code arg}: a package name. */
        public static final String CLEAR_APP_ASSIGNMENT = "clear_app_assignment";
    }

    /** Optional request extras for provider calls. */
    public static final class Extra {
        private Extra() {}
        /** Integer; only {@link ClusterTuneApi#VERSION} is accepted. */
        public static final String API_VERSION = "api_version";
        /** String; {@code get_current}'s {@code normal.revision}. Only for apply_profile and set_values. */
        public static final String EXPECTED_REVISION = "expected_revision";
    }

    /** Keys of every provider reply {@code Bundle}. */
    public static final class Result {
        private Result() {}
        public static final String API_VERSION = "api_version";
        public static final String OK = "ok";
        public static final String CODE = "code";
        public static final String MESSAGE = "message";
        /** A JSON object as a String. */
        public static final String DATA = "data";
    }

    /** Values of {@link Result#CODE}. Clients should treat unknown codes as failures. */
    public static final class ErrorCode {
        private ErrorCode() {}
        public static final String OK = "ok";
        public static final String UNKNOWN_METHOD = "unknown_method";
        public static final String INVALID_ARGUMENT = "invalid_argument";
        public static final String UNSUPPORTED_VERSION = "unsupported_version";
        public static final String PROFILE_NOT_FOUND = "profile_not_found";
        /** A profile name matched more than one profile; {@code data.matches} lists them. Use the ID or a longer name. */
        public static final String AMBIGUOUS_PROFILE = "ambiguous_profile";
        public static final String UNSUPPORTED = "unsupported";
        public static final String UNAVAILABLE = "unavailable";
        public static final String CONFLICT = "conflict";
        public static final String APPLY_FAILED = "apply_failed";
        public static final String SUPERSEDED = "superseded";
        public static final String PERSISTENCE_FAILED = "persistence_failed";
        public static final String OPERATION_FAILED = "operation_failed";
        public static final String RESPONSE_TOO_LARGE = "response_too_large";
        /** The user denied this app. Change it in ClusterTune's Settings, under App access. */
        public static final String ACCESS_DENIED = "access_denied";
        /** The user has not answered the access request yet (or dismissed it). Ask again after they approve. */
        public static final String ACCESS_PENDING = "access_pending";
    }

    /** ADB-only broadcast entry point; senders must hold android.permission.DUMP (ADB shell, root). */
    public static final class Shell {
        private Shell() {}
        public static final String RECEIVER = PACKAGE + "/.api.ShellApiReceiver";
        public static final String EXTRA_METHOD = "method";
        public static final String EXTRA_ARG = "arg";
    }
}
