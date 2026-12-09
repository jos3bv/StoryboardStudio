# BV Storyboarder 0.9.118

- Corrected per-layer pixel-alpha selection for all three drawing layers.
- Selection uses the layer's existing alpha and constrains both live brush previews and committed strokes, including erasing.
- Rebuilt the masked preview from the unmasked stroke for each dirty region to avoid cumulative alpha loss along antialiased edges.
- Kept the selection invisible on the canvas; the supplied lasso SVG remains the button icon in all three states.
- Restored the supplied `icons_svg/encuadrar lienzo.svg` for the canvas-fit control. No replacement or generated SVGs.
