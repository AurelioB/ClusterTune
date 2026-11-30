# Tasker plugin

ClusterTune is a standard Locale/Tasker action plugin, so automation apps that support these plugins can apply profiles, change CPU/GPU values, manage per-app assignments and read the current settings. It works with Tasker, MacroDroid, Automate and others that implement the same protocol.

## Actions

| Action | Setting | Runs |
| --- | --- | --- |
| **Apply profile** | A profile name or ID; the screen lists your profiles | [`profile.apply`](API-Methods#profileapply) |
| **Set CPU/GPU values** | [Short settings](API#short-settings-syntax), for example `cpu6.max=2400 gpu.max=600` | [`tuning.set`](API-Methods#tuningset) |
| **Assign an app** | The package, then a profile or settings, for example `com.example.game medium` | [`app.set`](API-Methods#appset) |
| **Remove an app assignment** | A package name | [`app.clear`](API-Methods#appclear) |
| **Read current settings** | Nothing | [`state.get`](API-Methods#stateget) |

Settings may contain the automation app's variables, for example `%profile` or `cpu6.max=%ceiling`; Tasker replaces them before each run. Frequencies are MHz unless they carry a unit, and snap to the nearest supported step, exactly as in the API.

## Adding an action

**Tasker:** in a task, tap **+** → **Plugin** → **ClusterTune**, then the pencil next to *Configuration*.
**MacroDroid:** add an action → **Third party plugins** (or **Plugins**) → **ClusterTune**.
**Automate:** add a **Plug-in action** block, choose **ClusterTune**, then **Configure**.

The first time an automation app opens ClusterTune's screen, ClusterTune asks **Allow *Tasker* to control ClusterTune?** Android tells ClusterTune which app opened the screen, so it knows whom it is allowing. After **Allow**, pick an action, fill in the setting, and tap **Save**. The automation app shows a summary such as *Apply profile: Medium Underclock*.

## Results

Each run returns local variables:

| Variable | Value |
| --- | --- |
| `%ct_ok` | `true` or `false` |
| `%ct_code` | `ok`, or an [error code](API#errors) such as `unavailable` or `access_denied` |
| `%ct_message` | The error message; empty on success |
| `%ct_data` | The reply data as JSON: for **Read current settings** the live settings (see [`state.get`](API-Methods#stateget)); for changes the applied values and any `adjusted` snapping |

On failure the action also sets `%errmsg` and reports an error to the automation app, so Tasker's *Continue Task After Error* option applies. Tasker waits up to 15 seconds for the result. Automation apps that do not support plugin results still run the action.

In Tasker, JSON fields can be read directly, for example `%ct_data.profile.name` after **Read current settings**.

## Access and security

- An automation app must be allowed once, in the plugin screen. A denied app sees "not allowed" there and cannot configure actions.
- When allowed, ClusterTune stores a random key for that app inside each saved action; you never see or copy it. Plugin actions arrive as broadcasts that do not identify their sender, so the key proves an action was configured by the app you allowed.
- **Settings → App access** controls the app at any time: switching it off makes its actions fail with `access_denied` immediately, switching it on again restores them. **Remove** forgets the app and its key: old actions fail until you open and save them again, which asks again.
- Every run is recorded in ClusterTune's History as `External API · Plugin · App`.

## Examples

**Small underclock on low battery (Tasker):**
1. Profile: *State → Power → Battery Level* 0–25.
2. Task: *Plugin → ClusterTune → Apply profile*, setting `small`.
3. Exit task: *Plugin → ClusterTune → Apply profile*, setting `medium`.

**Choose the profile from a variable:** set `%profile` to `large` in an earlier action, then use *Apply profile* with the setting `%profile`.

**Cap the GPU while charging:** *State → Power → Source: Any*, task *Set CPU/GPU values* with `gpu.max=600`; exit task `gpu.max=stock`.

**Show what is applied:** *Read current settings*, then *Alert → Flash* with `%ct_data.profile.name`.

**Per-game settings without keeping Tasker busy:** use *Assign an app* once (`com.example.game large`). ClusterTune then applies and restores those settings itself whenever the game is visible, the same as setting it up in ClusterTune's app-profile dialog.

**Handle errors:** enable *Continue Task After Error* on the ClusterTune action, then `If %ct_ok ~ false` → *Flash* `%ct_message`.

## Compatibility notes

- The plugin implements the Locale plugin protocol with Tasker's extensions (variable replacement, result variables, completion signal, requested timeout). It has been verified with a Locale-protocol test host; please report problems with a specific automation app in the [issues](https://github.com/AurelioB/ClusterTune/issues).
- ClusterTune's privileged setup (PServer or root) must work. Without it, changes fail with `unavailable`.
