# MeowTTY shell integration for zsh: the same marks and command log as integration.bash.
[[ -n $__MEOWTTY_SI ]] && return 0
__MEOWTTY_SI=1
zmodload zsh/datetime 2>/dev/null
autoload -Uz add-zsh-hook
typeset -gi __mt_running=0

__mt_line() { [[ -n $TMUX ]] && tmux display -p '#{e|+:#{history_size},#{cursor_y}}' 2>/dev/null || print -- -1 }

__mt_json() {
  local s=${1//\\/\\\\}
  s=${s//\"/\\\"}; s=${s//$'\t'/\\t}; s=${s//$'\n'/\\n}; s=${s//$'\r'/\\r}
  print -rn -- "\"$s\""
}

__mt_preexec() {
  print -n '\e]133;C\a'
  __mt_running=1
  [[ -n $MEOWTTY_STATUS ]] && print -r -- "{\"start\":$(__mt_line),\"cmd\":$(__mt_json "$1"),\"time\":$EPOCHSECONDS}" >> "$MEOWTTY_STATUS.cmds"
}

__mt_precmd() {
  local ec=$?
  if (( __mt_running )); then
    __mt_running=0
    print -n "\e]133;D;$ec\a"
    [[ -n $MEOWTTY_STATUS ]] && print -r -- "{\"end\":$(__mt_line),\"exit\":$ec,\"time\":$EPOCHSECONDS}" >> "$MEOWTTY_STATUS.cmds"
  fi
  print -n '\e]133;A\a'
  [[ $PS1 == *'133;B'* ]] || PS1="$PS1%{"$'\e]133;B\a'"%}"
}

add-zsh-hook preexec __mt_preexec
add-zsh-hook precmd __mt_precmd
