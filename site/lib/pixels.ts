/** Police 5 × 7 de l'appli (PixelFont.kt). */
const GLYPHS: Record<string, string[]> = {
  R: ["XXXX.", "X...X", "X...X", "XXXX.", "X.X..", "X..X.", "X...X"],
  E: ["XXXXX", "X....", "X....", "XXXX.", "X....", "X....", "XXXXX"],
  B: ["XXXX.", "X...X", "X...X", "XXXX.", "X...X", "X...X", "XXXX."],
  O: [".XXX.", "X...X", "X...X", "X...X", "X...X", "X...X", ".XXX."],
  Y: ["X...X", "X...X", ".X.X.", "..X..", "..X..", "..X..", "..X.."],
};

/** Cases pleines d'un mot, colonne par colonne et de bas en haut, comme des cubes qu'on empile. */
export function cells(word: string) {
  const list: { x: number; y: number }[] = [];
  [...word].forEach((letter, i) =>
    GLYPHS[letter].forEach((row, y) =>
      [...row].forEach((c, x) => {
        if (c === "X") list.push({ x: i * 6 + x, y });
      }),
    ),
  );
  return list.sort((a, b) => a.x - b.x || b.y - a.y);
}
