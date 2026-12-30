# ServerManager runtime checks

On December 20, 2026, the following isolated servers ran the matching development
core, ServerManager and Menus with an operator, a guest player and disposable
test plugins. All four passed and stopped cleanly. No production server or
existing world was used.

| Server | Java | Settings reload | Live JAR replacement |
| --- | --- | --- | --- |
| Spigot 1.20.1 | 17 | Main thread | Loaded v2 and restored permissions |
| Paper 1.21.8 build 60 | 21 | Main thread | Loaded v2 and restored permissions |
| Folia 1.21.8 build 6 | 21 | Global tick thread | Refused, original plugin stayed enabled |
| Sugarcane 26.4-DEV-4f5bf1b | 25 | Global tick thread | Refused, original plugin stayed enabled |

## Observed behavior

- The plugin list showed ServerManager. The addon imported settings from the
  old standalone directory and watch definitions from the previous preview.
  Original files were preserved. The new config omitted the old license key.
- The test player opened a scoped browser session from a chat link and an
  in-game inventory with `/sm edit Example`. Disconnecting invalidated the
  browser session. The guest could not get a panel link or perform a reload.
- The local HTTP tests checked single-use links, cookie authentication, origin
  rejection, folder confinement, command denial in file sessions, staged edits,
  approval, trusted writes and revocation. A Minecraft console command appeared
  in the live log. Browser layout and an external HTTPS proxy remain untested.
- The folder index included a newly created subfolder and rejected a request
  outside the session. Apply rejected both a cross-site request and a literal
  `null` origin before queuing edits.
- The file tests created a folder, uploaded and downloaded binary data, renamed
  a file, created a TAR.GZ, extracted TAR.GZ, ZIP and a stored RAR4 member, then
  deleted the test folder. Both forms of case matching worked on a long line.
- On Sugarcane the player opened YAML, confirmed deletion of a test key and
  used **Backup and save**. The backup contained the original data. A separate
  run with the matching router pin blocked a test command and listener in
  `world`, allowed both with `:ignore` and blocked both again with `wor*`.
  Console commands stayed available. An earlier unpinned control preserved
  the routing file and reported that the router was unavailable.
- Spigot reported a class loader warning when dynamically loaded addons
  referenced Allium despite their declared dependency. The tests completed.
  An intentionally invalid reload mapping produced the expected rejection on
  every server.

## Browser regression test

From the repository root, run

```sh
node --test addons/servermanager/src/test/js/panel-origin.test.js
```

This launches temporary headless profiles and serves the real login page,
editor and CodeMirror against a local test API. The test edits a fixture,
clicks Apply and checks the browser-generated request headers. It skips
missing engines. Set `FIREFOX` to a Firefox or Zen executable and `CHROMIUM` to
a Chromium executable to require specific browsers. Zen previously sent
`Origin: null` on Apply. Both Zen and Chromium now send the correct origin
without including the session path in the referrer.

## Repeating the reload test

Build [ReloadProbe](smoke/ReloadProbe.java) with a JDK 17+ and the Spigot
1.20 API on a disposable server. From this directory run

```sh
out="$(mktemp -d)"
javac --release 17 -cp "$SPIGOT_API" -d "$out" smoke/ReloadProbe.java
jar --create --file "$out/ReloadProbe.jar" -C "$out" smoke plugin.yml config.yml
```

1. Put the probe in `plugins/`. Install matching Allium, Menus and
   [ServerManager](../../../../addons/servermanager/README.md). Enable both addons
   and restart. Confirm the probe logs `token=initial`.
2. In `plugins/Allium/addons/ServerManager/reloads.yml` add
   `ReloadProbe: 'reloadprobe reload'` below `reload-commands`. Run `/sm reload`,
   `/sm pm list` and `/sm pm info ReloadProbe`. Check the approved command.
3. Change `token` in `plugins/ReloadProbe/config.yml`. Run
   `/sm pm reload ReloadProbe` from a player and repeat from console with a
   different value. Each request should read the new value exactly once with
   `console=true` and the original instance and loader. Check `global=true`
   on Folia and Sugarcane and `primary=true` on Spigot and Paper.
4. Try an invalid mapping such as `'reloadprobe %player%'`. The previous
   mapping must still work after `/sm reload` rejects the file. Next test
   `'menus reload'` for a wrong owner and `'reloadblocked reload'` for a denied
   console permission. Neither should increment the count. Restore the mapping
   with `'reloadprobe:reloadprobe reload'` and check it works again.
5. Request Allium and Menus reloads and inspect `/core alerts`. The two
   handlers can report restart requirements. A plugin without a handler or
   mapping stays enabled. Verify the guest cannot use `/sm` or see alerts.

## Repeating the replacement test

Use a disposable server only. With `SPIGOT_API` set to the absolute path of
the API JAR, run `bash replacement/build.sh`. The script prints a temporary
directory containing two versions of [JarProbe](replacement/JarProbe.java).

1. Start with just `JarProbe-1.0.jar` in `plugins/`. Check `/jarstatus` and
   record the instance and class loader identities.
2. On Spigot or Paper, enable both `plugin-manager.lifecycle-enabled` and
   `plugin-manager.reloadjar-enabled` in the addon config and run `/sm reload`.
   Copy `JarProbe-2.0.jar` into `plugins/` while the test server is running.
3. Run `/sm pm reloadjar JarProbe --jar JarProbe-2.0.jar`. Verify new identities,
   `code=2.0`, `permission restored=true` and `/jarstatus lazy` loading v2.
   Run `/sm pm disable JarProbe`, then `/sm pm enable JarProbe`. The latter
   must refuse to revive the closed class loader.
4. On Folia and Sugarcane issue `/sm pm reloadjar JarProbe` and verify a
   restart is required. There should be no disable call before shutdown.
5. Stop the disposable server. Keep these fixtures out of production.

## Build verification

```sh
./gradlew check :shadowJar :collectAddonJars :apiJar :platformJars
node --test addons/servermanager/src/test/js/*.test.js
```

The workspace run included MySQL 8.4 in a disposable container. It reported
2,621 JVM tests including 131 ServerManager tests, plus 97 JavaScript tests.
There were no failures or skips.

| Tested artifact | SHA-256 |
| --- | --- |
| Allium.jar | `f377613db4067551083d9334208d1cb0419f208e8b13a7f2f2bd8cbdc889972e` |
| Addon-ServerManager-1.0.6.jar | `f5a22f79ff2466eb440cde646a0892225f106bf6ee8df4f6d5dc436f7faaeb87` |
| Addon-Menus-1.0.6.jar | `2edc9e0935f32ed185c87e75213a1e2de52d742d9b51c5ab5d325d7cd3e40836` |
