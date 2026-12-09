# BV Storyboarder 0.9.134

- Explicitly request a no-title activity window.
- Reapply fullscreen and immersive insets after setContentView, after layout, on resume, and when window focus returns.
- Hide status, navigation, and caption insets while drawing the app edge-to-edge.
- Preserve the app's original 40dp header row and all editor functionality.
