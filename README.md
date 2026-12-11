# FiestaPlantTop

FiestaPlantTop shows how many tracked crop blocks are currently growing inside
LandClaimPlugin claims.

`/planttop` ranks crop types by total blocks across claimed chunks. Use
`/plantowners carrot` to rank claim owners by their current carrot count. You
can also use `/planttop carrot`. The `/plantop` spelling is accepted for the
overall board. Counts belong to the claim owner even if another player planted
the crop.

The plugin builds its index from claimed chunks at startup, then tracks normal
plant, break, growth, explosion, piston, and claim ownership events. It spreads
chunk scans over time, stores the index atomically, and reconciles it again on
startup and when an old claimed chunk is loaded. `/planttop rebuild` forces an
operator-only refresh. During a scan, command output says that counts are
provisional.

The count is the number of crop blocks currently present; it is not a lifetime
planting counter or a harvest total. Only the configured materials are counted.
Unclaimed land is excluded. A scan reads saved chunks only and will not generate
missing chunks.

## Requirements

- Paper or Purpur 1.21.11, Java 21+, and LandClaimPlugin with its public API.
- The LandClaimPlugin JAR is a build-time compile dependency and is not bundled
  or redistributed here.

## Build

Set `FIESTA_SERVER_HOME` to a Paper server installation containing its matching
server JAR, `libraries/`, and `plugins/LandClaimPlugin*.jar`, then run:

```sh
./build.sh
```

The plugin JAR is written to `dist/FiestaPlantTop.jar`. To run the core tests:

```sh
FIESTA_SERVER_HOME=/path/to/paper ./tests/run-core-tests.sh
```

## Commands

| Command | Result |
| --- | --- |
| `/planttop` | Top tracked crops across all claims |
| `/planttop <crop>` | Top claim owners for that crop |
| `/plantowners <crop>` | Top claim owners for that crop |
| `/planttop rebuild` | Rebuild the index; operators only |

Tracked crops and scan intervals can be changed in `plugins/FiestaPlantTop/config.yml`.
