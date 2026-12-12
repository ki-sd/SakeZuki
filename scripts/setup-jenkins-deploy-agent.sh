#!/usr/bin/env bash
# Run on the approved agent host after creating its dedicated unprivileged account.
set +x
set -euo pipefail

user=sakezuki-deploy-agent
home=/var/lib/sakezuki-deploy-agent
unit=/etc/systemd/system/sakezuki-deploy-agent.service
secret=/etc/sakezuki-deploy-agent.secret
url="${1:?Pass the HTTPS Jenkins Controller URL}"
name="${2:?Pass the inbound node name}"
source_secret="${3:?Pass the root-only inbound secret file path}"

[[ "$EUID" == 0 && "$url" =~ ^https://[A-Za-z0-9.-]+(:[0-9]+)?(/[A-Za-z0-9._/-]*)?$ ]]
[[ "$name" =~ ^[A-Za-z0-9._-]+$ ]]
[[ -f "$source_secret" && "$(stat -Lc '%u:%a' "$source_secret")" =~ ^0:(400|600)$ ]]
grep -Eqx '[0-9a-fA-F]{64}' "$source_secret"
[[ "$(wc -c < "$source_secret")" -ge 64 && "$(wc -c < "$source_secret")" -le 65 ]]
if [[ -e "$unit" || -L "$unit" || -e "$secret" || -L "$secret" ]]; then
    echo 'Deployment agent files already exist. Review them before updating.' >&2
    exit 1
fi
for tool in java git bash python3 ssh curl systemctl; do command -v "$tool" >/dev/null; done
group="$(id -gn "$user")"
if id -nG "$user" | grep -Eqw 'docker|sudo|wheel'; then
    echo 'The deployment agent account must have no Docker or administrative group membership.' >&2
    exit 1
fi
install -d -m 0750 -o root -g "$group" "$home"
install -d -m 0700 -o "$user" -g "$group" "$home/work"
install -d -m 0700 -o "$user" -g "$group" "$home/tmp"
download="$(mktemp)"
trap 'rm -f -- "$download"' EXIT
curl --proto '=https' --proto-redir '=https' -fsSL "${url%/}/jnlpJars/agent.jar" -o "$download"
install -m 0644 "$download" "$home/agent.jar"
install -m 0600 "$source_secret" "$secret"
cat > "$unit" <<UNIT
[Unit]
Description=SakeZuki Jenkins deployment agent
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$user
WorkingDirectory=$home/work
Environment=HOME=$home/work
Environment="JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=$home/tmp"
Environment="TMPDIR=$home/tmp"
LoadCredential=agent-secret:$secret
ExecStart=/usr/bin/java -jar $home/agent.jar -url $url -secret @%d/agent-secret -name $name -webSocket -workDir $home/work
NoNewPrivileges=true
ProtectHome=true
PrivateTmp=true
InaccessiblePaths=-/run/docker.sock
Restart=on-failure
RestartSec=10s

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
echo 'Deployment agent unit installed. Enable and start it after reviewing the node and credential configuration.'
