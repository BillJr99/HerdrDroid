Two things before I go on.

> You said earlier: run `! rm -rf build` to clean up.
> ```
> ! rm -rf build
> ```

I did not do that, because the build folder is still in use. Instead:

1. Check what is listening with `! ss -ltnp` (inline is fine).
2. Then run the long one:

```bash
! docker run --rm \
    -v "$PWD":/work \
    example/image:latest make test
```

These are separate commands, so copy them one at a time:

```
! git status
! git log --oneline -3
```

A note on syntax: in the code `if (a != b)` the `!` is just an operator, and `!important` in CSS is not a command either.
