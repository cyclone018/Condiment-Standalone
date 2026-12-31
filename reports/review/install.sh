#!/bin/sh
# Adds Condiment Review to your app launcher and puts condiment-review on your PATH (~/.local/bin).
D=$(cd "$(dirname "$0")" && pwd)
mkdir -p ~/.local/bin ~/.local/share/applications
ln -sf "$D/condiment-review" ~/.local/bin/condiment-review
cat > ~/.local/share/applications/condiment-review.desktop <<EOD
[Desktop Entry]
Type=Application
Name=Condiment Review
Comment=Mod reports, Quest ratings and pull requests for Condiment-Mods
Exec=$D/condiment-review
Icon=mail-mark-important
Terminal=false
Categories=Development;
EOD
echo "Installed: Condiment Review is in your app launcher, and condiment-review is on your PATH."
