# Storage, Space scrolls to its folder list. Bug of the user (2026-11-29): the Space part did not scroll, because the part sat in a
# weight(1f) box inside the scroll column of the page. The folder group at the end was out of reach.
# covers: app/src/main/kotlin/.*/(Storage|GlassStorage|GlassKit|Files)\.kt
tab Storage
tap Space
see "Phone"
see "Auto Clean"
step "scroll down: the top group leaves the screen"
pp scroll down >/dev/null 2>&1; pp scroll down >/dev/null 2>&1
pp texts | grep -qxF "Phone" && fail "the Space part does not scroll (\"Phone\" is still on the screen)"
step "the Files part scrolls too"
top; tap Files; see "Filter by name"
pp scroll down >/dev/null 2>&1
alive
tap Projects
