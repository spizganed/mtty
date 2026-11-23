# Opens every Settings page, then goes Back. Catches a crash on open (2026-11-23: a scroll inside the scroll of a dialog),
# a page that does not come back to Settings, and a Back that leaves the app.
settings
for row in Appearance Terminal "Alerts and Bubbles" Agents Accounts Models "Scheduled Chats" "Linux Systems" Permissions \
  Servers Desktop "Developer Tools" "mtty Sync" "Backup and Restore" "Errors and Logs" "Setup Guide" "About mtty"; do
  step "$row"
  # "Agents" is also the header of its section: the row is the second node.
  if [ "$row" = Agents ]; then open_row Agents 2; else open_row "$row"; fi
  sleep 2
  alive
  back
  # Back returns to the Settings list (its title shows), and the row is still there.
  see Settings 8; find_exact "$row" || fail "Back did not return to the Settings list"
done
