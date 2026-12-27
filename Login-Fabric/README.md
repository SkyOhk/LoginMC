# LoginMC (Fabric, server side)

Dialog login/register for Fabric servers. Same features as the Paper plugin:
vexbot tag bypass, AuthMe import, same-IP sessions, attempt limit, timeout bossbar, limbo teleport.
Players need NO mod installed.

## Two jars, one source
- `mc-1.21.11`  -> `LoginMC-fabric-1.21.11-1.0.0.jar`  (Minecraft 1.21.11, remap loom)
- `mc-26`       -> `LoginMC-fabric-26.x-1.0.0.jar`     (Minecraft 26.x, unobfuscated loom)
Both build from `shared/`.

## Build
Needs a Gradle wrapper (run `gradle wrapper` once, Gradle 9.1+) and JDK 25 (JDK 21 is enough for the 1.21.11 jar only).

    gradle :mc-1.21.11:build
    gradle :mc-26:build

Jars land in `mc-*/build/libs/` (use the one WITHOUT `-sources`).

Before building, open `mc-26/gradle.properties` and set `minecraft_version`, `loader_version` and
`fabric_api_version` to the exact 26.x you run (see https://fabricmc.net/develop). Same for
`mc-1.21.11/gradle.properties`. `loom_version` is in the root `gradle.properties`.

## Install
Put the jar plus Fabric API in `mods/`. First start creates `config/loginmc/` (config.yml, lang/, import/, accounts.db).

## AuthMe import
Drop `authme.db` into `config/loginmc/import/`, then run `/import-passwords` (or `/import-passwords authme`).
Only AuthMe is supported (SHA256 hashes). Old passwords keep working and are upgraded to PBKDF2 on next login.

## Admin permission
Console always works. Ops are detected when the Minecraft version allows it; if `/import-passwords` says
"no permission", add your name to `admins:` in `config/loginmc/config.yml`.

## Prompt mode
`prompt: dialog` (vanilla dialog screens) or `prompt: title` (title/subtitle + `/login <pw>`, `/register <pw> <pw>`).

## If something breaks
- Crash on start mentioning `CommandsMixin` or `PlayerListMixin`: start with `-Dloginmc.extras=false`
  (turns off command blocking and the duplicate-name block) and send me the log.
- Compile errors in `DialogUi.java`: the dialog classes are the part most likely to differ between versions.
  Meanwhile you can use `prompt: title` after deleting that file's body, or send me the error.
