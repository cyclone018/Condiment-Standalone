# The version a build carries (sourced by build.sh and build_patcher.sh).
#   Official builds (the release workflow on GitHub, or RELEASE=1): the VERSION file, as it is (0.3.0).
#   Built from source: VERSION and the commit it was built from (0.3.0-1a2b3c4, "-dirty" with uncommitted changes).
#   The maintainer's test builds (a .test_build counter here, never committed): the next patch version (or the one in
#   .test_version, also never committed) and -T<n>, n
#   counting up with every build (0.3.1-T4), so each test build can be told apart in the game and the patcher.
# build_patcher.sh runs build.sh: the version it took is passed down (CONDIMENT_BUILD_VERSION), not worked out twice.
if [ -n "${CONDIMENT_BUILD_VERSION:-}" ]; then
    VERSION=$CONDIMENT_BUILD_VERSION
else
    BASE=$(tr -d ' \n' < VERSION)
    if [ -n "${GITHUB_ACTIONS:-}" ] || [ "${RELEASE:-}" = 1 ]; then
        VERSION=$BASE
    elif [ -f .test_build ]; then
        IFS=. read -r V1 V2 V3 <<< "$BASE"
        NEXT="$V1.$V2.$((V3 + 1))"
        [ -s .test_version ] && NEXT=$(tr -d ' \n' < .test_version)   # the release being worked towards, when it's not the next patch
        N=$(( $(cat .test_build 2>/dev/null || echo 0) + 1 ))
        echo "$N" > .test_build
        VERSION="$NEXT-T$N"
    else
        COMMIT=$(git rev-parse --short=7 HEAD 2>/dev/null || echo source)
        if [ "$COMMIT" != source ] && [ -n "$(git status --porcelain --untracked-files=no 2>/dev/null)" ]; then COMMIT="$COMMIT-dirty"; fi
        VERSION="$BASE-$COMMIT"
    fi
    export CONDIMENT_BUILD_VERSION=$VERSION
fi
