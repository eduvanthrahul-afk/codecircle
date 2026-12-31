# The C++ sandbox image: gcc with <bits/stdc++.h> already compiled, which takes most of the
# time out of a typical run. A precompiled header only applies when the flags match, so keep
# these in step with the CPP compile command in Language.java.
FROM gcc:14
RUN set -e; \
    h=$(find /usr/local/include/c++ -path '*/bits/stdc++.h' ! -path '*/32/*' | head -n 1); \
    test -n "$h"; \
    g++ -O2 -std=c++17 -x c++-header -o "$h.gch" "$h"
