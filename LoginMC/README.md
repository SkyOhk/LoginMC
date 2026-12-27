# LoginMC

Dialog-based login/register plugin for Paper 26.3 with AuthMe import and a bot bypass tag.

## Build
Requires JDK 25 and Gradle 9.1+ (or open the folder in IntelliJ and run the `build` task).

    gradle build

The jar is `build/libs/LoginMC.jar`. If the Paper API version does not resolve, edit `paperVersion` in `gradle.properties`.

## Install
1. Remove AuthMe and your old login plugin, put `LoginMC.jar` in `plugins/`.
2. Start the server once (creates `plugins/LoginMC/`).
3. Stop (or not), put your AuthMe `authme.db` into `plugins/LoginMC/import/`.
4. Run `/import-passwords` in console or as op. Old passwords work immediately and are upgraded to PBKDF2 on the player's next login.

## Bots
Any player/bot with the vanilla tag `vexbot` (`/tag <name> add vexbot`) skips login/register completely.
The tag is checked every tick during the 1-second blindness wait (and until login finishes), so it is fine to add it right after the bot joins.

## Commands
- `/import-passwords` import AuthMe (loginmc.admin)
- `/changepassword <old> <new>`
- `/unregister <player>` (loginmc.admin)
- `/loginmc reload` (loginmc.admin)
- `/login`, `/register` only re-open the screen

## Language
`config.yml` -> `language: tr`. Files live in `plugins/LoginMC/lang/`. Copy `tr.yml` to e.g. `de.yml`, translate, set `language: de`.
Messages use MiniMessage.
