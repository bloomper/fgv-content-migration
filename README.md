# fgv-content-migration

The one-time migration of FGV's file archive and the old MediaWiki (`spexipedia.fgv.nu`) into Spexipedia,
Spexarkivet, Spexify, Spexflix and Spexgram. Design: `fgv-spexipedia-spec/docs/content-import.md`, section 6.
Everything goes through each application's **import API** as the service account `fgv-content-migration`
(`IMPORT` on the five clients, `SYNC` on Spexipedia), so no tool here knows an application's tables. Spexregister
and Nyuppsättning migrate on their own (`spexregister-migration` takes the archive's *Poster i Spexet* sheets and *played
by*); the Subsonic library stays in `fgv-spexify-migration`.

Archive this repo when the migration is done.

## Steps

```
inventory                     walk the archive, hash every file           → work/inventory.tsv
coverage                      dry run of the folder rules: where every file goes, or why not → work/coverage.md, .tsv
propose <proposal>… | all     what each source would import               → work/proposals/<proposal>.json
(by hand)                     read and correct the proposals
try <proposal>                a dry run through the import API            → work/results/<proposal>-dry-run.json
apply <proposal>              import for real                              → work/results/<proposal>.json, work/ids/<app>.json
forget <app> <source prefix>  remove what an import made that nobody published or changed, to start again
report                        what the proposals hold; archive files no rule places → work/report.md, work/unassigned.tsv
```

Proposals: `spexipedia` (spex pages, characters, scenes, numbers from the archive), `spexipedia-wiki` (articles,
categories, facts and redirects from the old wiki), `archive` (documents and arrangements), `archive-wiki` (the spex
books of the song register, with their songs), `spexify` (albums and tracks of the archive's audio), `spexify-wiki`
(the discography: the wiki's record pages and the song register's records, as albums whose tracks wait for their
audio), `spexflix` (videos and collections), `spexgram` (albums and photos). Each record goes to its master only
(`fgv-infra-deploy` `docs/data-ownership.md`): records are Spexify's, books Spexarkivet's. A record or a spex book that
also has audio or a scan in the archive arrives twice, marked `_note` in the proposal, for an editor to merge.

Order: Spexipedia starts with its base data (spex, revivals, categories, tasks, with fixed ids), so nothing is
migrated for it. Apply `spexipedia` and `spexipedia-wiki` first; the other proposals refer to Spexipedia's numbers as
`ref:spexipedia:<source key>`, and their records that refer to a number not yet applied wait (`WAITING`) until it is. Every step can be run again: source keys
make the applications update what they made, and leave alone what an editor has changed (`KEPT`). A record whose
content is the same as last time is `UNCHANGED` and is not applied again, so a number's credits are resolved against
Spexregister's spexare **when the number is first imported**, and not by a later run. Run `spexregister-migration`
(without the archive's sheets) before `apply spexipedia`, so that the spexare exist; its *played by* step needs the
characters this migration makes, and runs afterwards. A credit that is only an initial is never looked up and stays
unresolved, for editors.

Kinds are read from the applications' APIs: the service account needs `IMPORT` on Spexipedia, Spexarkivet, Spexify,
Spexflix and Spexgram, and Spexify and Spexflix let `IMPORT` read their kinds (they once asked for `USER`).

## Reading a proposal

Records are grouped, mostly by spex folder; a group is never split over two batches. Each group has `match`: how
its spex was found (`exact`, `fuzzy` with a score, `none`) and why. A group matched to nothing has `"skip": true`:
fill in `spexId` (or add a line to `rules/spex-titles.tsv` and propose again) and remove the skip. Set `"_skip": true`
on a record to leave it out. Keys starting with `_` are notes and are never sent. `unplaced` lists the files the
proposal could not use, and why.

Everything arrives unpublished, for editors to check and publish.

## Rules are data

`src/main/resources/rules/*.tsv`; a file of the same name in `work/rules/` replaces the built-in one without a build.

| File                 | What                                                                              |
|----------------------|-----------------------------------------------------------------------------------|
| `refused.tsv`        | Extensions an application refuses whatever their type (reported as not taken)      |
| `folders.tsv`        | Where each archive path goes (first match wins), the kind, and what is skipped     |
| `targets.tsv`        | The types of file each target takes (a rule may narrow it: `archive.document:document`) |
| `spex-titles.tsv`    | Archive or wiki titles that Spexipedia spells differently                          |
| `information.tsv`    | Fields of `Information - <spex>.xlsx` → spex page fields or facts                  |
| `number-columns.tsv` | Columns of `Musik - <spex>.xlsx` → number fields and credit kinds                  |
| `wiki-fields.tsv`    | Infobox fields of the old wiki → spex page facts and recording fields              |
| `extensions.tsv`     | File types by extension                                                            |

Kinds are never named in code: a rule names a kind, or takes it from a folder name, and the proposal matches it
against the application's kinds and their aliases, read from its API (and kept in `work/kinds/`, which `coverage`
uses when an application cannot be reached). A kind an application does not have is created by the import
(`CREATE_MISSING_KINDS`, on by default); `coverage` marks those `(new)`.

`coverage` sorts every file into: mapped (to which targets and kinds), pending (worth keeping, but no application
takes it yet: target `pending`), left out by a rule (`skip`, with the rule's note), left out because the target does
not take that type of file, and no rule. It needs only the inventory.

## Running

Locally, against the local stack (`fgv-infra-deploy`), with the archive mounted (e.g. `sshfs fgv-archive:/tank/import/fgv/archive /archive -o ro`; on a Mac the root volume
is read-only, so mount it in your home folder instead, e.g. `~/mnt/archive`):

```
KEYCLOAK_CLIENT_SECRET=… ARCHIVE_ROOT=/archive ./gradlew bootRun --args='inventory'
```

On the archive server, which has Docker but no Java: `./gradlew bootJar`, copy the repo (or just `bin/` and
`build/libs/`) there, fill in `bin/migrate.env` from `bin/migrate.env.example`, and run `bin/migrate.sh inventory`,
`bin/migrate.sh propose all`, … The first inventory hashes 283 GB; later ones reuse the hashes of unchanged files.

Against staging, where Cloudflare Access is in front of every hostname: run `bin/migrate.sh` on the staging server,
with the archive mounted there (a FUSE mount such as sshfs needs `-o allow_other` for Docker to read it):

```
DOCKER_NETWORK=fgv-staging ARCHIVE_HOST_PATH=/mnt/archive bin/migrate.sh try spexipedia
```

In `bin/migrate.env`, point the URLs at the containers, and use the staging client's secret:

```
KEYCLOAK_TOKEN_URL=http://keycloak-server:8080/auth/realms/fgv/protocol/openid-connect/token
SPEXIPEDIA_API_URL=http://spexipedia-api:8080
ARCHIVE_API_URL=http://archive-api:8080
SPEXIFY_API_URL=http://spexify-api:8080
SPEXFLIX_API_URL=http://spexflix-api:8080
SPEXGRAM_API_URL=http://spexgram-api:8080
```

Staging with little disk: videos are 86 % of the archive (263 of 307 GB). `bin/make-staging-mirror.py` makes a mirror
of the archive in which every video is a fake of the same container, codec, size, frame rate, interlacing, audio and
duration (black, silent, a few MB; `--max-seconds` cuts them short), and everything else is copied. Run it where the
archive is and ffmpeg is, then run every step against the mirror (`ARCHIVE_HOST_PATH=<mirror>`, and a `WORK_ROOT` of its
own, as the hashes are the fakes'). All the metadata is migrated; only the pictures and sound of the videos are not real.

Not migrated: the committees' working files in `Allmänt` (but for make-up, tours, technique, press cuttings,
testaments, records and the spex book, wherever they are kept), `2. Osorterat／Inskickat` (the report lists it for an
editor to look through), Gyckeljouren, the doodles and Karaoke. Documents of FGV's own, of no spex (rule spex mode
`none`): synopses of spex never staged, the songbooks and the 50th jubilee go to Spexarkivet without a spex. The song
register (`0. Allt samlat/Spexlåtregister.xlsx`, columns in `rules/register-columns.tsv`) links the wiki's record
tracks to numbers, and adds to `spexipedia-wiki` the records the wiki has no page for and the spex books
(Chalmersspex I–VII, medium *Spexbok*). See `rules/folders.tsv` and `coverage`.

## Tests

`./gradlew test`. `WikiLiveTest` proposes from the real wiki when asked:
`WIKI_LIVE_WORK=<folder> SPEX_FOLDERS=<file of "<year> <title>" lines> ./gradlew test --tests '*WikiLiveTest'`.

## When the migration is done

Disable the client `fgv-content-migration` in Keycloak: in the admin console under *Clients → fgv-content-migration*,
turn *Enabled* off, or run in `fgv-infra-deploy`:

```shell
. ./.env
kcadm() { docker compose exec -T keycloak-server /opt/keycloak/bin/kcadm.sh "$@"; }
kcadm config credentials --server http://localhost:8080/auth --realm master \
  --user "$KEYCLOAK_ADMIN" --password "$(cat secrets/KEYCLOAK_ADMIN_PASSWORD)"
id=$(kcadm get clients -r "$KEYCLOAK_REALM" -q clientId=fgv-content-migration --fields id --format csv --noquotes | tr -d '\r')
kcadm update "clients/$id" -r "$KEYCLOAK_REALM" -s enabled=false
```

The client may write through the import API of five applications and read Spexipedia's change feed, and nothing needs
it once the content is in. Remove its secret from `bin/migrate.env` as well. To run a step again later, enable the
client first.

