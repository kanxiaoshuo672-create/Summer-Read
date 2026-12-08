# ChineseTypography host JVM regression tests

Run from the repository root with Python 3 and a JDK (`java`, `javac` on PATH):

```sh
python3 tests/typography/run.py --compare-head
```

Without `--compare-head`, only the working-tree implementation is tested. With it,
the script reads the real production class from `git show HEAD:src/com/dsh/watchreader/ChineseTypography.java`,
compiles it in a fresh temporary directory, runs the same suite, then compiles and
runs the working-tree class in another directory. No checkout, production source,
manifest, build configuration, or device is modified. Temporary directories are
removed by Python's TemporaryDirectory context manager.

A successful comparison requires all of the following:

1. Both versions compile successfully (a compilation failure does not count as a reproduced regression).
2. HEAD fails with the specific `internal CharacterStyle transition` assertion.
3. Every test passes against the working-tree implementation.

Once the fix is committed to HEAD, use the ordinary command: `--compare-head`
intentionally refuses to report success if HEAD also passes.

## What is tested

The 15 cases check:

- Minimal doubles' clipped span subsequences, independent containers, object identity,
  exclusive touching boundaries, and recursive `CharacterStyle.wrap` delegation,
  including preservation of the `MetricAffectingSpan` type.
- Atomic `人！」` and `吗！？` groups; both screenshot sentences reconstructed from
  the reported text; mixed Chinese/English punctuation; emoji surrogate boundaries;
  empty/plain text; groups not crossing paragraph breaks.
- No **outer** CharacterStyle overlapping a ReplacementSpan except that replacement,
  and no internal CharacterStyle transitions. This stronger structural condition
  also excludes internal MetricAffectingSpan transitions (the relevant Android
  TextLine replacement segmentation mechanism).
- Punctuation compression retained **inside** the nested text.
- Full-range StyleSpan split into independently wrapped left/right fragments with
  original flags and working delegated style behavior, while the nested run keeps
  its clipped style.
- Search BackgroundColorSpan retained inside the run and outside as applicable.
- Styles crossing two groups retain both nested fragments and all three outside
  fragments, including wrappers of wrappers.
- Outer ParagraphStyle identity, range and flags retained; inner paragraph styles
  stripped.
- Existing styles touching, but not overlapping, the run remain outside.
- Source text and spans remain unchanged when applying typography to a display copy,
  matching the production API's documented ownership of that display builder.

## Scope and limitations

This is a **host JVM structural regression suite, not a device rendering test**.
The script embeds minimal Android test doubles and compiles the actual production
class, rather than duplicating its algorithm. Span substring clipping, identity,
wrapping, overlap selection and transitions are modeled for the exercised cases.
Canvas and StaticLayout drawing are no-ops; width measurement is deliberately
synthetic. Tests inspect the private nested text before lazy layout construction.

The suite does not claim to execute Android TextLine, verify pixels, font shaping,
line breaking, actual glyph advances, bidi behavior, platform-specific paragraph
validation, or every Android span flag/priority/editing rule. It establishes the
structural precondition that prevents the known repeated replacement draw and
checks preservation of styled content. Final visual verification still requires
an Android device or emulator.
