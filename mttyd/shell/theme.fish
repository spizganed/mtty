# The mtty look for fish: colors of the terminal palette, the cat orange for the folder and the prompt mark.
# integration.fish sources this file after the user's config.fish. A prompt of your own (starship, tide) stays.
# To keep your own colors too, put `set -g mtty_theme 0` in ~/.config/fish/config.fish.

set -l orange C88814
set -l muted brblack

# Syntax colors of the command line.
set -g fish_color_normal normal
set -g fish_color_command $orange
set -g fish_color_keyword $orange
set -g fish_color_param normal
set -g fish_color_option cyan
set -g fish_color_quote green
set -g fish_color_escape cyan
set -g fish_color_redirection magenta
set -g fish_color_operator magenta
set -g fish_color_end $muted
set -g fish_color_comment $muted --italics
set -g fish_color_error red
set -g fish_color_valid_path --underline
set -g fish_color_autosuggestion $muted
set -g fish_color_selection --background=$muted
set -g fish_color_search_match --background=$muted
set -g fish_color_history_current --bold
set -g fish_color_cancel $muted
set -g fish_color_cwd $orange
set -g fish_color_cwd_root $orange
set -g fish_color_user $muted
set -g fish_color_host $muted
set -g fish_color_host_remote $muted
set -g fish_color_status red

# The completion list under the command line.
set -g fish_pager_color_progress $muted
set -g fish_pager_color_prefix $orange --bold
set -g fish_pager_color_completion normal
set -g fish_pager_color_description $muted
set -g fish_pager_color_selected_background --background=$muted
set -g fish_pager_color_selected_prefix $orange --bold
set -g fish_pager_color_selected_completion white
set -g fish_pager_color_selected_description white

# ls: folders blue, links cyan, programs green. Folders that everyone can write to (/tmp) get no green box.
set -gx LS_COLORS 'rs=0:di=34:ln=36:mh=0:pi=33:so=35:do=35:bd=33:cd=33:or=31:mi=31:su=31:sg=31:ca=0:tw=34:ow=34:st=34:ex=32'

# A prompt that the user set does not come from fish itself ("embedded:" since fish 4, its functions folder before).
set -l from (functions --details fish_prompt)
if not string match -qr '^(embedded:|n/a$)' -- $from; and not string match -q -- "$__fish_data_dir/functions/*" $from
    exit 0
end

# The prompt: the folder in orange, the git branch in grey, the exit code in red when a command failed, then the mark.
function fish_prompt
    set -l last $status
    set_color C88814
    printf '%s' (prompt_pwd)
    set_color brblack
    printf '%s' (fish_vcs_prompt ' %s')
    if test $last -ne 0
        set_color red
        printf ' [%s]' $last
    end
    set_color C88814
    if fish_is_root_user
        printf ' # '
    else
        printf ' ❯ '
    end
    set_color normal
end

# No mode mark at the left: the prompt carries all.
function fish_mode_prompt
end
