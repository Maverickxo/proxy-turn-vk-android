# Samsung source selection and tunnel UI smoke

Device: Samsung SM-S928B, serial `RFCX716P5JY`  
Package: `net.shadowlink.client`  
Build: `1.6.4-shadowlink.46` (`versionCode=100`)

Release APK SHA-256 after the final rebuild: `864d57c66b67729b5673c08bfb1bbae2da760411e9b37a3eac8db87e366781dc`.
The verifier pulled the installed `base.apk` from Samsung and matched this checksum.

## Checks performed

1. Opened the saved profile `Samsund` (`arrakisnl.duckdns.org:56000`) from **Подключения**.
2. The profile detail displayed `WG через VK TURN`, `Гостевой доступ`, and `Для следующего запуска`.
3. Opened **Источник доступа**. The screen displayed all three source families:
   - `Личный VK` — 4 saved links;
   - `VK сервера` — 4 saved device hashes;
   - `VK WorkSpace` — saved call link.
4. Verified the effective selection. The profile detail and source screen both reported
   `Для следующего запуска: VK WorkSpace`.
5. Opened **VK сервера**. It reported `Не используется: администратор выбрал другой источник`
   and retained `При следующем подключении: VK WorkSpace`. This is the expected managed-policy
   restriction; the UI does not pretend that a disabled source was selected.
6. Started the profile. Android VPN management reported `net.shadowlink.client` as the active
   VPN package. The home screen showed `VPN подключён` and `VK WorkSpace`; the foreground
   notification title was `VPN подключён`. The session accumulated traffic (`0.03 МБ` received,
   `0.02 МБ` sent in the captured interval).
7. Stopped the tunnel. The home screen returned to `Не подключено` / `Подключить`.
8. Installed the same APK over the existing installation with `adb install -r`. The
   `firstInstallTime` stayed `2026-11-29 13:14:21`, version remained build 100, and the
   saved `Samsund` profile was still present after relaunch.
9. Started WorkSpace again and force-stopped the application while the tunnel was active.
   The foreground VPN notification disappeared, Android returned to a non-VPN network, and
   relaunching the app showed `Не подключено`. This confirms stale-session cleanup after a
   process death.

## Result

Source display, managed-source resolution, real WorkSpace tunnel startup, home-screen source
label, system VPN state, notification, and clean disconnect all passed on the connected Samsung.
The remaining limitation is intentional policy behavior: this managed profile cannot freely
switch to Personal VK or VK server from the device while the administrator assigns WorkSpace.
