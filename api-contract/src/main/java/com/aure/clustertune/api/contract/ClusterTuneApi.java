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
 *   <li>Apps holding {@link #PERMISSION_CONTROL_PROFILES}: {@code ContentResolver.call(Uri.parse(URI), method, arg, extras)}
 *       with a {@link Method}, optional {@link Extra} values, and a reply {@code Bundle} keyed by {@link Result}.</li>
 *   <li>ADB shell: the same calls through {@code content call}, or {@link Shell} where firmware omits {@code content}.</li>
 *   <li>Automation apps (Tasker, MacroDroid): explicit broadcasts described by {@link Automation}.</li>
 * </ul>
 */
public final class ClusterTuneApi {
    private ClusterTuneApi() {}

    public static final int VERSION = 1;
    public static final String PACKAGE = "com.aure.clustertune";
    public static final String AUTHORITY = "com.aure.clustertune.api";
    public static final String URI = "content://" + AUTHORITY;
    /** Runtime permission an app requests from the user before calling the provider. */
    public static final String PERMISSION_CONTROL_PROFILES = "com.aure.clustertune.permission.CONTROL_PROFILES";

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
        /** {@code arg}: a profile ID from {@link #LIST_PROFILES}. */
        public static final String APPLY_PROFILE = "apply_profile";
        /** {@code arg}: a JSON settings object (partial update to the saved normal settings). */
        public static final String SET_VALUES = "set_values";
        public static final String LIST_APP_ASSIGNMENTS = "list_app_assignments";
        /** {@code arg}: a JSON assignment object. */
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
        public static final String UNSUPPORTED = "unsupported";
        public static final String UNAVAILABLE = "unavailable";
        public static final String CONFLICT = "conflict";
        public static final String APPLY_FAILED = "apply_failed";
        public static final String SUPERSEDED = "superseded";
        public static final String PERSISTENCE_FAILED = "persistence_failed";
        public static final String OPERATION_FAILED = "operation_failed";
        public static final String RESPONSE_TOO_LARGE = "response_too_large";
        /** Automation calls only: missing, unknown or revoked token. */
        public static final String UNAUTHORIZED = "unauthorized";
    }

    /** ADB-only broadcast entry point; senders must hold android.permission.DUMP (ADB shell, root). */
    public static final class Shell {
        private Shell() {}
        public static final String RECEIVER = PACKAGE + "/.api.ShellApiReceiver";
        public static final String EXTRA_METHOD = "method";
        public static final String EXTRA_ARG = "arg";
    }

    /**
     * Broadcast entry point for automation apps, which cannot hold {@link #PERMISSION_CONTROL_PROFILES}.
     *
     * <p>Send every request as an explicit broadcast to {@link #RECEIVER_CLASS} in {@link #PACKAGE}.
     * <ol>
     *   <li>{@link #ACTION_REGISTER} with {@link #EXTRA_PACKAGE} set to the automation app's own package.
     *       ClusterTune asks the user; on approval it sends {@link #ACTION_REGISTERED} with {@link #EXTRA_TOKEN}
     *       only to that package (and shows the token once), otherwise {@link #ACTION_REGISTRATION_DENIED}.</li>
     *   <li>{@link #ACTION_CALL} with {@link #EXTRA_TOKEN}, {@link #EXTRA_METHOD} (a {@link Method}) and optional
     *       {@link #EXTRA_ARG}, {@link #EXTRA_EXPECTED_REVISION} and {@link #EXTRA_REQUEST_ID}. ClusterTune sends
     *       {@link #ACTION_RESULT} only to the registered package, with the result extras below.</li>
     * </ol>
     */
    public static final class Automation {
        private Automation() {}
        public static final String RECEIVER_CLASS = "com.aure.clustertune.api.AutomationReceiver";

        public static final String ACTION_REGISTER = "com.aure.clustertune.action.REGISTER";
        public static final String ACTION_CALL = "com.aure.clustertune.action.CALL";
        /** Sent by ClusterTune to the registering package. */
        public static final String ACTION_REGISTERED = "com.aure.clustertune.action.REGISTERED";
        public static final String ACTION_REGISTRATION_DENIED = "com.aure.clustertune.action.REGISTRATION_DENIED";
        public static final String ACTION_RESULT = "com.aure.clustertune.action.RESULT";

        public static final String EXTRA_PACKAGE = "com.aure.clustertune.extra.PACKAGE";
        public static final String EXTRA_TOKEN = "com.aure.clustertune.extra.TOKEN";
        public static final String EXTRA_METHOD = "com.aure.clustertune.extra.METHOD";
        public static final String EXTRA_ARG = "com.aure.clustertune.extra.ARG";
        public static final String EXTRA_EXPECTED_REVISION = "com.aure.clustertune.extra.EXPECTED_REVISION";
        /** Any string; echoed in {@link #ACTION_RESULT} so a caller can match replies. */
        public static final String EXTRA_REQUEST_ID = "com.aure.clustertune.extra.REQUEST_ID";

        /** {@link #ACTION_RESULT} extras: boolean, String, String (may be absent), JSON object String. */
        public static final String EXTRA_OK = "com.aure.clustertune.extra.OK";
        public static final String EXTRA_CODE = "com.aure.clustertune.extra.CODE";
        public static final String EXTRA_MESSAGE = "com.aure.clustertune.extra.MESSAGE";
        public static final String EXTRA_DATA = "com.aure.clustertune.extra.DATA";
    }
}
