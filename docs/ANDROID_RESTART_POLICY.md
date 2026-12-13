# Android restart policy

The selected profile, VK session metadata and verified managed snapshot are
persisted atomically in the existing encrypted stores. A process restart can
therefore restore the selected profile through `TunnelService.restoreTunnel`.

The app intentionally does **not** register `BOOT_COMPLETED` and does not
auto-start a VPN after a device reboot. Android requires an explicit user
action (and, on supported releases, a VPN confirmation) before a VPN may be
started; silently enabling a tunnel after reboot would violate that permission
boundary. The user can start the saved profile from the app, launcher shortcut,
or the system tile after the device is ready.
