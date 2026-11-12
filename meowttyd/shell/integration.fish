# MeowTTY shell integration for fish: the same marks (no B) and command log as integration.bash.
# No "Welcome to fish" line when a window opens.
set -g fish_greeting

if set -q __MEOWTTY_SI
    exit 0
end
set -g __MEOWTTY_SI 1

# The MeowTTY colors and prompt, unless the user keeps their own (`set -g meowtty_theme 0` in config.fish).
if not set -q meowtty_theme; or test "$meowtty_theme" != 0
    source (status dirname)/theme.fish
end
set -g __mt_running 0

function __mt_line
    # Only inside tmux: a PTY host session keeps the lines itself (OSC 133 marks).
    if set -q TMUX
        tmux display -p '#{e|+:#{history_size},#{cursor_y}}' 2>/dev/null; and return
    end
    echo -1
end

function __mt_json
    set -l s (string join \n -- $argv)
    set s (string replace -a '\\' '\\\\' -- $s)
    set s (string replace -a '"' '\\"' -- $s)
    set s (string replace -a \t '\\t' -- $s)
    printf '"%s"' (string join '\\n' -- $s)
end

function __mt_preexec --on-event fish_preexec
    printf '\e]133;C\a'
    set -g __mt_running 1
    if set -q MEOWTTY_STATUS
        printf '{"start":%s,"cmd":%s,"time":%s}\n' (__mt_line) (__mt_json $argv[1]) (date +%s) >>$MEOWTTY_STATUS.cmds
    end
end

function __mt_postexec --on-event fish_postexec
    set -l ec $status
    set -g __mt_running 0
    printf '\e]133;D;%s\a' $ec
    if set -q MEOWTTY_STATUS
        printf '{"end":%s,"exit":%s,"time":%s}\n' (__mt_line) $ec (date +%s) >>$MEOWTTY_STATUS.cmds
    end
end

function __mt_prompt --on-event fish_prompt
    printf '\e]133;A\a'
end
