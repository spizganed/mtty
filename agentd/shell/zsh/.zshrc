# The user's ~/.zshrc, then the MeowTTY integration. ZDOTDIR goes back to the home folder.
__mt_dir=${ZDOTDIR:h}
ZDOTDIR=$HOME
[[ -f $HOME/.zshrc ]] && . "$HOME/.zshrc"
. "$__mt_dir/integration.zsh"
