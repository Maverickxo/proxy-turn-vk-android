# Samsung source selection and tunnel UI smoke

Device: Samsung SM-S928B, serial `RFCX716P5JY`  
Package: `net.shadowlink.client`  
Build: `1.6.4-shadowlink.46` (`versionCode=100`)

Release APK SHA-256 after the final rebuild: `65ab96f9c5b1009fafbc23163fa1fae4929c3ff467c16539623c4ee6e169d4d1`.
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
   restriction; the UI does not pretend that an unassigned server source was selected.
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
10. Opened the Android WorkSpace source editor and pressed **Создать звонок WorkSpace**.
    The live UI call returned a new canonical `https://calls.myteam.mail.ru/join/...` link and
    displayed `Ссылка звонка создана. Нажмите сохранение.`. After **Сохранить и выбрать
    WorkSpace**, the source screen reported `Ссылка звонка сохранена`; the newly saved link
    connected successfully and the home screen again showed `VPN подключён / VK WorkSpace`.
11. Disabled Wi‑Fi and waited for validated LTE on `rmnet_data0`. WorkSpace connected with
    Android reporting a VPN network whose underlying network was that LTE interface. While
    the tunnel was active, `ping -c 3 1.1.1.1` and `ping -c 2 calls.myteam.mail.ru` both
    completed with 0% packet loss. Wi‑Fi was then restored; the VPN stayed connected during
    the handover and was stopped cleanly afterwards.

12. With the same managed profile, **Использовать личный VK** changed the next source to
    `Личный VK`. Returning to the source screen kept the WorkSpace editor available, and
    **Сохранить и выбрать WorkSpace** changed the next source back to `VK WorkSpace`.

13. On the final APK, with the profile still assigned Personal VK, the VK Server screen showed the administrator restriction and the pool operation button was disabled (`enabled=false` in Samsung UI dump); no server operation was sent.
14. Reopened the final APK after that check, started the saved WorkSpace profile, and observed `VPN подключён / VK WorkSpace` plus Android `CONNECTED` for `net.shadowlink.client`. Tapping **Отключить** returned the home screen to `Не подключено / Подключить` and Android reported `DISCONNECTED`.
15. On the same final APK, selected **Использовать личный VK**, started the profile, and observed `VPN подключён / Личный VK` with Android `CONNECTED`. After disconnecting, restored **WorkSpace** with **Сохранить и выбрать WorkSpace**; the home screen was left disconnected.

## Result

Source display, managed-source resolution, real WorkSpace tunnel startup, home-screen source
label, system VPN state, notification, and clean disconnect all passed on the connected Samsung.
The remaining policy restriction is intentional: this profile cannot select VK Server unless
the administrator assignment is Server. Personal VK and WorkSpace remain available and were
both switched on the device.

## Compact menu regression

The Connections screen was rebuilt after reducing the visual scale: the page title is 22sp, the add action is 50dp high, connection cards use compact 14sp labels, and shared menu rows use 14/12sp text with a 36dp icon tile. Touch targets remain at least 48dp through the surrounding row/button surfaces. Samsung screenshot `/tmp/shadowlink_connections_final.png` shows the updated layout on `RFCX716P5JY`.

## App-wide density pass

The shared typography scale and button/card primitives were reduced across the main, Connections, Settings, profile detail, source configuration, backup, deployment, diagnostics, logs and exception screens. Explicit 52/54/56dp action heights were normalized to 48/50dp while preserving touch targets. Samsung screenshots for Home, Connections, Settings and profile detail were captured after installing the rebuilt APK over the existing app; no navigation or saved profile state was lost.
