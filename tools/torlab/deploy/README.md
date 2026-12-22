# Dedicated onion gateway — deployment runbook (development only)

This prepares a private lab gateway for Milestone 6 live Tor verification. Do not expose it as
a production service, reuse production secrets, or route everyday chat through it.

## 1. Host and package setup

Use a dedicated private Linux host (not the production app host). Suggested layout:

```sh
sudo useradd --system --home-dir /var/lib/ss-torlab --shell /usr/sbin/nologin ssgateway
sudo install -d -m 750 -o root -g ssgateway /opt/secret-squirrel-lab /etc/ss-torlab
sudo install -d -m 700 -o ssgateway -g ssgateway /var/lib/ss-torlab
sudo git clone --branch development/0.3.0-torlab https://github.com/smillie79/secret-squirrel-android.git /opt/secret-squirrel-lab
python3 -m venv /opt/secret-squirrel-lab/venv
sudo /opt/secret-squirrel-lab/venv/bin/pip install -r /opt/secret-squirrel-lab/tools/torlab/requirements.txt
sudo chown -R root:ssgateway /opt/secret-squirrel-lab
sudo chmod -R g+rX,o-rwx /opt/secret-squirrel-lab
```

Use a dedicated DNS hostname and publicly trusted TLS certificate/full chain for the gateway.
Use a boring, non-descriptive hostname: publicly trusted certificates are published in
Certificate Transparency logs, so anyone can discover the name. Keep the private key readable
only by root and the gateway group:

```sh
sudo install -m 640 -o root -g ssgateway fullchain.pem /etc/ss-torlab/fullchain.pem
sudo install -m 640 -o root -g ssgateway key.pem /etc/ss-torlab/key.pem
```

## 2. Per-pair credentials and epochs

Run the bootstrap script for each fresh pair; it creates four distinct 64-hex token files and
never prints their values:

```sh
sudo install -d -m 750 -o root -g ssgateway /etc/ss-torlab/tokens
sudo /opt/secret-squirrel-lab/tools/torlab/deploy/bootstrap_pair.sh /tmp/ss-pair-101
sudo install -m 640 -o root -g ssgateway /tmp/ss-pair-101/tor-a /etc/ss-torlab/tokens/tor-a
sudo install -m 640 -o root -g ssgateway /tmp/ss-pair-101/tor-b /etc/ss-torlab/tokens/tor-b
sudo install -m 640 -o root -g ssgateway /tmp/ss-pair-101/direct-a /etc/ss-torlab/tokens/direct-a
sudo install -m 640 -o root -g ssgateway /tmp/ss-pair-101/direct-b /etc/ss-torlab/tokens/direct-b
sudo rm -rf /tmp/ss-pair-101
```

Deliver each token privately to the intended phone. The gateway rejects equal tokens or
cross-route reuse. The APK's messaging identity epoch (`configure.py --epoch`) is separate from
the Tor and direct transport epochs; keep the gateway `--tor-epoch`/`--direct-epoch` values equal
to the APK `TOR_EPOCH`/`DIRECT_EPOCH` (the service unit templates 303/404). Use fresh tokens,
epochs, database and APK config for each new pair/test round.

## 3. Tor onion service

On the host running Tor, map the onion service to the loopback gateway port (see
`../torrc.example`):

```text
HiddenServiceDir /var/lib/tor/ss-text-lab/
HiddenServiceVersion 3
HiddenServicePort 443 127.0.0.1:9443
```

The gateway itself listens on `127.0.0.1:9443` with TLS terminated in Python; Tor carries raw
TCP end-to-end to it. Record the generated v3 hostname from
`/var/lib/tor/ss-text-lab/hostname` and pass that file to
`tools/torlab/configure.py --onion-file ...` only on the build machine. Do not configure direct
TCP passthrough on 443 for Tor-only use. For an optional direct WSS lab test, add restricted
firewall allowlisting/passthrough for the same certificate hostname to 9443 and remember direct
WSS exposes tester IPs and can correlate activity; separate credentials do not guarantee
unlinkability.

## 4. Install and start the service

Copy `ss-torlab-gateway.service` to `/etc/systemd/system/`, adjust epochs/paths/user if needed,
then:

```sh
sudo systemctl daemon-reload
sudo systemctl enable --now ss-torlab-gateway.service
sudo systemctl status ss-torlab-gateway.service
sudo journalctl -u ss-torlab-gateway.service --since today
```

The gateway suppresses access logging (errors are returned as `{"ok":false}`). Verify logs do
not contain tokens, roles, ciphertexts or plaintext. Verify the service is bound to loopback
only:

```sh
ss -ltnp | grep 9443
```

## 5. Live verification checklist (pending hardware/infrastructure)

- Build the lab APK with `configure.py --host <cert-hostname> --onion-file ... --cert ...
  --backup-cert ... --epoch 101 --tor-epoch 303 --direct-epoch 404`; verify default APK exclusion
  and lab isolation with `tools/torlab/test/verify_apk.py`.
- Install Orbot on S24/test devices, enable a loopback SOCKS port (9050 by default), connect,
  optionally configure obfs4 or WebTunnel bridges manually. Confirm `Check route` reaches the
  relay through Tor.
- Verify cross-route strict affinity: both phones must be on the same route; a Tor-sent envelope
  is absent from the direct mailbox and cannot be ACKed via direct. Switching routes is manual
  and does not expose the other route's mailbox.
- With Orbot stopped, capture device traffic/DNS and confirm no direct relay connection or DNS
  lookup for the relay hostname from the lab. Restart Orbot/retry with a bridge.
- Test wrong/rotated primary and backup pins, network transitions (Wi-Fi ↔ mobile), sleep/battery
  recovery, and two-phone pairing/messaging. For the first two-phone test keep both phones on
  Tor; do not switch routes mid-conversation. Never commit real tokens, hostnames, private keys
  or captures containing personal data. Check `git status` before every commit, stage explicit
  paths rather than `git add .` while gateway files/tokens exist, and enable GitHub push
  protection as an extra check (do not rely on it to catch random-hex tokens).

## 6. Retention and teardown

The gateway database records roles, timing, fingerprints, key packages and opaque envelopes.
TTL cleanup is request-driven; acknowledged rows remain until expiry for deduplication; TTL does
not erase SQLite remnants or backups. Keep the host/dev database non-production and isolated.
At the end of a test round stop the service, remove `/var/lib/ss-torlab`, `/etc/ss-torlab/tokens`
and the Tor hidden-service directory, clear test app storage, and retire tokens/epochs.
