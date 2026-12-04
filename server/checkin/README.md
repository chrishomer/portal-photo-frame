# Check-in service

A Cloudflare Worker that lets you see and manage Portals running this app from anywhere.
Portals can't be reached from outside their home network, so each one checks in here every
15 minutes (every minute in live mode):

- **It sends** its app version, settings, album status, photo counts, screen state, free storage,
  its last ~300 app log lines and its last crash. Never photos.
- **It gets back** settings changes and commands you queued on the status page: sync the album,
  check for an app update, start the slideshow, show the update install prompt, live mode.

The status page (`/`) asks for the admin token and shows every Portal, its status and recent log,
a settings form and action buttons. The free Cloudflare plan is enough: one Portal uses about 100
of the 1,000 free storage writes a day.

## Set up (once)

```bash
cd server/checkin
npm install
npx wrangler login                                  # opens Cloudflare in the browser
npx wrangler kv namespace create DEVICES            # paste the printed id into wrangler.toml
openssl rand -hex 24                                # a new admin token: save it in your password manager
npx wrangler secret put ADMIN_TOKEN                 # paste that token
npx wrangler deploy                                 # prints https://portal-frame-checkin.<you>.workers.dev
```

Then put that address in `checkin.url` at the top of the repo, rebuild and install the app
(`./install.sh`). The Portal appears on the status page within a minute of starting.

## Test locally

```bash
cd server/checkin
printf 'ADMIN_TOKEN=%s\n' "$(openssl rand -hex 24)" > .dev.vars   # local token, not committed
npm run dev                                                      # http://localhost:8787
CHECKIN_URL=http://10.0.2.2:8787 ANDROID_SERIAL=emulator-5554 ../../install.sh
```

`10.0.2.2` is this Mac as seen from the Android emulator (`../../emulator.sh start`); the app only
allows plain HTTP to that address.

## Security

- Each Portal makes its own random id and secret on first run and registers on its first check-in;
  after that only the same secret is accepted for that id. At most 25 devices can register.
- Admin calls need `Authorization: Bearer <ADMIN_TOKEN>`. For a second lock on the status page,
  put it behind Cloudflare Access (Zero Trust → Access → Applications) for your email only.
- Settings and commands are checked against a fixed list on both the Worker and the Portal.
