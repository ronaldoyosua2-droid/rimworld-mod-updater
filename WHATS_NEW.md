### 🐛 Fixed
- 🗡️ **"Download finished but no files arrived" on mods that were already up to date** — the `.rimdroid_workshop` note that KenshiDroid / RimDroid keep in each mod folder was counted as an extra file, so ModSync started an empty download and reported a failure. That note is now ignored and never deleted, and when no file changed nothing is downloaded: the mod is simply marked **up to date ✓**.
- 🔁 After ModSync updates a mod, its `.rimdroid_workshop` note gets the new Workshop version too, so KenshiDroid / RimDroid don't think the mod still needs an update.
