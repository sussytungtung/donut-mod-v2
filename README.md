# Donut Pay Alerts 0.6.0 (Fabric, Minecraft 1.21.11)

## Build it on GitHub (use a computer)
1. Make a GitHub account and a new repository.
2. Unzip this project and upload everything inside the folder to the repository.
   `.github/workflows/build.yml` must be there. If your computer hides the `.github`
   folder, use "Add file > Create new file", type that path, and paste its contents.
3. Open the Actions tab and wait for "Build mod". If it did not start, press "Run workflow".
4. Download the `donut-pay-alerts` artifact and unzip it. Use the jar without "sources" in its name.

## Install
Install Fabric Loader (0.18.0 or newer) for 1.21.11. Put Fabric API for 1.21.11 and the
mod jar in your `mods` folder.

## Test
`/paytest 5`, `/paytest 10`, `/paytest 25`, `/paytest 40`, `/paytest 70`,
`/paytest 150`, `/paytest 250`, `/paytest 500`, `/paytest 1b`
Real alerts only trigger on servers with "donutsmp" in the address.

`/paytest combo` (five at once), `/payboard`, `/payboard demo`, `/payflash` (screen flashes on/off)

The leaderboard counts payments received while the mod is running and is saved in
`config/donutpayalerts-leaderboard.properties`.

## Notes
- The payer's real skin shows if they are in your player list; otherwise a default face.
- The mod only reads chat. Check the DonutSMP rules (rules.donutsmp.net) before using it.
