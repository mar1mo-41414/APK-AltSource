#!/bin/bash
systemctl --user disable --now apk-altsource.service
rm -f "$HOME/.config/systemd/user/apk-altsource.service"
systemctl --user daemon-reload
