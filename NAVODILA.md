# Navodila za ustvarjanje APK datoteke na GitHubu (brez zmogljivega računalnika)

1. Vse datoteke iz tega ZIP arhiva razpakirajte v eno mapo na računalniku.
2. Pojdite na https://github.com in se prijavite (ali ustvarite brezplačen račun).
3. Kliknite zeleni gumb **New** za nov repozitorij, vpišite ime (npr. `dahua-monitor`) in kliknite **Create repository**.
4. Na strani novega repozitorija kliknite povezavo **uploading an existing file**.
5. Povlecite vse razpakirane datoteke in mape (vključno s skrito mapo `.github`, `app`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`) v okno brskalnika.
   *Opomba: Če vaš brskalnik pri vlečenju ne prenese skrite mape `.github`, kliknite **Add file -> Create new file**, v polje za ime vpišite `.github/workflows/build.yml` in vanj prilepite vsebino te datoteke.*
6. Na dnu kliknite **Commit changes**.
7. Pojdite na zavihek **Actions** na vrhu repozitorija – videli boste, da se je zagnal proces **Build Android APK**.
8. Počakajte približno 2–3 minute, da se pojavi zelena kljukica. Kliknite na zaključen proces, se pomaknite na dno pod **Artifacts** in prenesite **DahuaAlarmMonitor-APK** (v njem je `app-debug.apk`, ki ga namestite na tablico).
