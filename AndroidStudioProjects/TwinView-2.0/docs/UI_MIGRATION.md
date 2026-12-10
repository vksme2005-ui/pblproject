# UI migration from TwinView 1.x

Reused (visual identity only): factory background photo, TwinView gear logo, dark glass card
(`bg_card_dark`), brushed-silver button, maroon action buttons, copper accents, timeline row,
key/value row, stat bars, status colours, the login/register card composition and wording.
Nothing from the old Firebase/Firestore/Storage code, OpenCV preprocessing, scan pipeline or
identification engine was copied.

| TwinView 1.x screen | TwinView 2.0 | Changes |
|---|---|---|
| MainActivity (login) | `LoginFragment` in `AuthActivity` | Material text fields with inline errors, password toggle, forgot-password flow |
| RegisterActivity | `RegisterFragment` | password rules shown up front; email-confirmation aware |
| DashboardActivity | `DashboardFragment` | live RPC summary, maintenance overdue/due, status bars, recent activity, pull-to-refresh |
| MyAssetsActivity | `AssetListFragment` | search + status chips, counts, FAB, empty/error states |
| AssetDetailActivity | `AssetDetailFragment` (“Digital twin”) | photos (camera/gallery), profile, specs, recent inspections/maintenance, quick actions |
| AddMachineActivity | `AssetEditFragment` | one form for add/edit; dropdowns; date picker; specs “Key: value” |
| dialog_maintenance | `MaintenanceListFragment` + `MaintenanceEditFragment` | full record (type, status, cost, downtime, next due) |
| ScanMachineActivity | `InspectionFormFragment` / `InspectionDetailFragment` | replaced image identification with a guided inspection checklist + AI summary |
| ReportsActivity | `ReportsFragment` | live overview + server-generated CSV reports |
| — | `AssistantFragment`, `SettingsFragment` | new |

Consistency improvements: one theme (no per-view hardcoded colours), shared styles, shared
loading/empty/error panel, bottom navigation instead of button-only navigation, edge-to-edge insets,
accessibility headings/labels, all strings in `strings.xml`.
