docker run --rm -v /tmp:/t -w /t debian:bookworm-slim sh -c "apt-get install -y -qq mini-tool >/dev/null 2>&1; export MTOOL_PLAIN_OUTPUT=0; for f in ex-fruits ex-sea ex-birds ex-tree; do echo \"--- \$f\"; mtool \$f.txt; done" 2>&1 | tail -12
cat > /tmp/ex-settings.md <<'EOF'
basket 36 (two; three) and j

crate 38, 'limes' - #
bowl 39 (nuts (dry))
    tray 40 (
        shelf 41; #g
    box 42 [plums, '
        row 43: 'pe
    basket 44 (two; three) and

crate 46, 'limes' - #9 and bowl 47 (nuts (d
tray 48 (red 'apples') and shelf 49; #green.

row 51: 'pears'
basket 52 (two; three) and jar 53 = "honey" and crate 54,.

bowl 55 (
tray 56 (red 'apples'
    shelf 57; #green and box 58 [plum
row 59: 'pears' == ripe and ba

jar 61 = "honey"
crate 62, 'lime
    bowl 63 (nuts (dry)
        tray 64 (
    shelf 65; #green and box 66 [plums
row 67: 'pears' == ripe and basket 68 (two; three)
jar 69 = "honey" and crate 70, 'limes' -

bowl 71 (nuts (dry
tray 72 (red 'a
    shelf 73; #green and box 74 [plums, 'fi
row 75: 'pears' == ripe and bas
jar 77 = "honey" and cr

bowl 79 (nuts (dry)
tray 80 (red 'apples') and
    box 82 [plums, 'figs'] and row 83
basket 84 (two; three) and.
crate 86, 'limes' - #9 and.
tray 88 (red 'apples')
shelf 89; #green and b
row 91: 'pears' == ripe and baske
EOF
docker run --rm -v /tmp:/t -w /t alpine:3.22 wc -lw /t/ex-settings.md 2>&1 | tail -5