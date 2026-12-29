# mtty shell integration for bash. mttyd starts the shells of the app with it.
# - OSC 133 marks (A prompt, B input, C output, D;exit end): the PTY host keeps the lines itself.
# - With MTTY_STATUS set (a session of mttyd): one JSON line for each command start and end in
#   "$MTTY_STATUS.cmds". mttyd finds the output of a command by those lines and the marks.
[ -n "$__MTTY_SI" ] && return 0
__MTTY_SI=1
__mt_run="${MTTY_STATUS:-${TMPDIR:-/tmp}/mtty-si.$$}.run"

__mt_json() {
  local s=${1//\\/\\\\}
  s=${s//\"/\\\"}; s=${s//$'\t'/\\t}; s=${s//$'\n'/\\n}; s=${s//$'\r'/\\r}
  # A typed Ctrl+V Esc and its like: raw, they make the line no JSON, and mttyd leaves the command out.
  local c u
  while [[ $s =~ [[:cntrl:]] ]]; do
    c=${BASH_REMATCH[0]}
    printf -v u '\\u%04x' "'$c"
    s=${s//"$c"/"$u"}
  done
  __mt_j="\"$s\""
}

# PS0 runs this in a subshell just before the command: so it can only print and write files.
__mt_preexec() {
  printf '\e]133;C\a'
  printf 1 > "$__mt_run"
  if [ -n "$MTTY_STATUS" ]; then
    local cmd __mt_j now=${EPOCHSECONDS:-}
    [ -z "$now" ] && printf -v now '%(%s)T' -1
    cmd=$(HISTTIMEFORMAT='' history 1)
    if [ "$cmd" = "$__mt_hist" ]; then
      # Not in the history: a space in front or HISTIGNORE keeps it out, with "ignoredups" also a repeat. PS0 does not get the
      # typed text, and the last line of the history is another command.
      case ":$HISTCONTROL:" in
        *:ignoreboth:*|*dups:*) cmd="(repeated or hidden)" ;;
        *) cmd="(hidden)" ;;
      esac
    else
      cmd=${cmd#"${cmd%%[! ]*}"}
      cmd=${cmd#"${cmd%%[!0-9]*}"}
      cmd=${cmd#"${cmd%%[! ]*}"}
    fi
    __mt_json "$cmd"
    printf '{"start":-1,"cmd":%s,"time":%s}\n' "$__mt_j" "$now" >> "$MTTY_STATUS.cmds"
  fi
}

__mt_precmd() {
  local ec=$?
  if [ -s "$__mt_run" ]; then
    : > "$__mt_run"
    printf '\e]133;D;%s\a' "$ec"
    if [ -n "$MTTY_STATUS" ]; then
      local now=${EPOCHSECONDS:-}
      [ -z "$now" ] && printf -v now '%(%s)T' -1
      printf '{"end":-1,"exit":%s,"time":%s}\n' "$ec" "$now" >> "$MTTY_STATUS.cmds"
    fi
  fi
  [ -n "$MTTY_STATUS" ] && __mt_hist=$(HISTTIMEFORMAT='' history 1)
  case "$PS1" in
    *'133;A'*) ;;
    *) PS1='\[\e]133;A\a\]'"$PS1"'\[\e]133;B\a\]' ;;
  esac
  return $ec
}

# __mt_precmd goes first, so that it sees the exit code of the command.
if (( BASH_VERSINFO[0] > 5 || (BASH_VERSINFO[0] == 5 && BASH_VERSINFO[1] >= 1) )); then
  PROMPT_COMMAND=(__mt_precmd "${PROMPT_COMMAND[@]}")
else
  PROMPT_COMMAND="__mt_precmd${PROMPT_COMMAND:+;$PROMPT_COMMAND}"
fi
PS0="${PS0}"'$(__mt_preexec)'
