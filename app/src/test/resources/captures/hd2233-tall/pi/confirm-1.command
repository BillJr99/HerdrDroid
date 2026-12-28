cat > /tmp/ex-fruits.txt <<'EOF'
shelf 1; #gree
  box 2 [plums, 'f
    row 3: 'pears' =             bas
          jar 5 = "honey" and crate.
          bowl.                  tray 8 (red 'apples') and
box 10 [plums, 'figs'] and row   bask
jar 13 =.
crate 14, 'limes' - #9 and bow   tray
shelf 17;
EOF
cat > /tmp/ex-sea.txt <<'EOF'
box 18 [plums, 'figs'] and row 19: 'pears' ==   basket 20.
jar 21 =.
EOF
cat > /tmp/ex-birds.txt <<'EOF'
crate 22, 'limes'.
  bowl 23 (nuts (dry)) and tray 24 (red 'apples').
box 26 [plums, 'figs'] and ro                   bask
jar 29 =.
EOF
cat > /tmp/ex-tree.txt <<'EOF'
crate 30, 'limes' - #9 and.
tray 32 (red 'apples') and sh                   box
row 35: '
EOF
echo written; docker run --rm -v /tmp:/t -w /t debian:bookworm-slim sh -c "apt-get update -qq && apt-get install -y -qq mini-tool >/dev/null 2>&1 && mtool --version | head -1 && for f in ex-fruits ex-sea ex-birds ex-tree; do echo \"--- \$f\"; mtool \$f.txt; done" 2>&1 | tail -20