import type { Locator, Page } from '@playwright/test';

export async function pointAtSymbol(page: Page, editor: Locator, name: string) {
  const point = await editor.evaluate((element, symbol) => {
    for (const line of Array.from(element.querySelectorAll('.cm-line')).reverse()) {
      const start = (line.textContent ?? '').lastIndexOf(symbol);
      if (start < 0) continue;
      const walker = document.createTreeWalker(line, NodeFilter.SHOW_TEXT);
      let offset = start + Math.floor(symbol.length / 2);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        const length = node.textContent?.length ?? 0;
        if (offset >= length) {
          offset -= length;
          continue;
        }
        const range = document.createRange();
        range.setStart(node, offset);
        range.setEnd(node, offset + 1);
        const rect = range.getBoundingClientRect();
        return { x: rect.x + rect.width / 2, y: rect.y + rect.height / 2 };
      }
    }
    throw new Error(`Símbolo no visible en el editor: ${symbol}`);
  }, name);
  await page.mouse.move(point.x, point.y);
  return point;
}
