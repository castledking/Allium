# Allium Voting

On Paper or Spigot, place the Voting addon JAR in `plugins/Allium/addons/`. The 26.x Fabric and NeoForge builds already include Voting. Enable `addons.enabled.voting` in Allium's `config.yml` and restart. The following paths are relative to `plugins/Allium/addons/Voting/`.

1. Fill in the URLs and service names in [sites.yml](core/src/main/resources/voting/sites.yml). Disable unused entries with `enabled: false`. Aliases point to the same cooldown and retry history.
2. Choose your rewards in [rewards.yml](core/src/main/resources/voting/rewards.yml). The examples give real items. Voting queues commands and messages for offline players by default.
3. Configure the listener in [config.yml](core/src/main/resources/voting/config.yml). Set `enabled: true` there and run `/votes reload`. Only one Votifier receiver can use a given address and port. Use the public key for protocol v1 and the private per-service token or default token for v2. Keep the private key and tokens off public sites.
4. Check `/votes status`. Test with `/votes test Steve planetminecraft`. This counts a real vote and pays the configured rewards. Repeated packets for the same voter and site within a minute are ignored, including across restarts.

Players have `allium.vote` for `/vote`, `allium.votes` for `/votes` and `/votes top [day|week|month|all]`, and `allium.votes.others` for `/votes <name>`. The test, status and reload tools require `allium.votes.admin` (operator by default).

The first vote starts a 120-second window per player. `delayed-broadcast.message` accepts `%player%`, `%votecount%`, `%votes%` and `%times%`. The window stays anchored to the first vote. Explicit `[broadcast]` rewards still run immediately.

## Vote page

Enable `web.enabled`, set `web.public-url` and forward the configured path, including its prefix, through your HTTPS proxy. Pass through streaming responses for `/api/events`. Players get a one-time personal link from `/vote` with their name, skin avatar, streak and live cooldowns. Never publish a personal link. Use the public URL to embed the page on your own site.

List allowed parent origins in `web.embed-origins`. Set `web.embed-sites` to site IDs that permit voting in an iframe. An external link remains available for sites that block frames or require a separate captcha window. A page visit never awards a vote. The server waits for the list's Votifier packet.

## Legacy installations

On first setup Voting copies missing YAML files and keys from the old `plugins/Allium/voting/` folder. It also recognizes legacy site, listener and reward keys. Without existing keys it can reuse NuVotifier's RSA files and default YAML token. Review older explicit broadcast actions to avoid duplicate announcements. New vote records and pending rewards live in `data/players.json`, with a separate `data/votes.log`. Existing SQL vote history is left untouched and is not imported.
