# Manual screenshot evidence
WutInspector can compare two screenshots deliberately selected by the user from Android's system document picker. Only screenshots that the user owns or is authorized to test should be selected. There is no MediaProjection, accessibility capture, OCR, background capture, touch logging, game or third-party app integration.

1. Select the **before** and **after** images individually.
2. Preview each image. Drag on each preview to cover sensitive regions with opaque black pixels. The source pixel buffer is overwritten, and redacted pixels from either image are excluded from the measurement. Selecting the image again starts a fresh review.
3. Confirm the two review checkboxes and compare.
4. Share the result text deliberately, or return it to the calling activity if it requested the reviewed summary. No screenshot bytes, filename, URI, or OCR results are included.

The decoder limits each encoded file to 12 MiB, source dimensions to 8192 per side and 32 million pixels, and decoded samples to 1024 per side. If sample dimensions differ but aspect ratios differ by no more than 1%, a normalized smaller grid is used and the report explains the resampling limitation. The comparison reports both exact RGB change and change above a maximum per-channel RGB difference of 8, excluding masked pixels. If aspect ratios differ by more than 1% or no pixels remain after redaction, the percentages are explicitly unavailable. Device orientation, compression, rendering animation, scale and alignment affect results; pixel differences do not identify which code, function or interaction caused the change. Selection UTC times are not image capture times.

Source images and redaction masks are retained only in activity memory; no URI permissions are persisted. Screenshots of the review activity and recent-task thumbnails are blocked with FLAG_SECURE. Clearing or leaving the screen discards the image data; after a process restart images must be selected again.

## Integration
Declare a non-exported activity:
```xml
<activity android:name=".ScreenshotReviewActivity" android:exported="false"/>
```
Launch via an explicit intent with `ScreenshotReviewActivity.EXTRA_ENGLISH` Boolean. Optional `EXTRA_RETURN_SUMMARY=true` enables the user's explicit “Use reviewed summary” button, which returns `RESULT_OK` with `RESULT_SUMMARY` text. Normal launch provides a text-only Android share action.

JVM tests cover RGB difference, transparent pixels, redaction geometry and destruction, conservative mask exclusion during resizing, invalid dimensions and coordinates, all-masked and incompatible-aspect cases. Physical-device picker, preview and drag should be checked separately.
