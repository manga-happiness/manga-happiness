import { describe, expect, it } from 'vitest';
import { htmlAttribute, htmlText, parseHtml, selectAll, selectFirst } from './html-documents.js';

describe('SDK HTML documents', () => {
  it('selects with descendant, class, id and attribute selectors in document order', () => {
    const root = parseHtml(
      '<div class="lista principal"><table class="t"><tr><td align="left"><a href="/a?x=1&amp;y=2">Um</a></td>' +
        '<td align="right"><i>(01/02/2020)</i></td></tr><tr><td align="left"><a href="/b">Dois</a></td></tr></table></div>' +
        '<select id="s"><option value="a">1</option><option value=\'b\'>2</option></select>',
    );
    const rows = selectAll(root, '.lista.principal .t tr');

    expect(rows).toHaveLength(2);
    expect(htmlAttribute(selectFirst(rows[0]!, 'td[align="left"] a'), 'href')).toBe('/a?x=1&y=2');
    expect(htmlText(selectFirst(rows[0]!, 'td[align=right] i'))).toBe('(01/02/2020)');
    expect(selectAll(root, '#s option').map((option) => htmlAttribute(option, 'value'))).toEqual(['a', 'b']);
    expect(selectFirst(root, '.missing')).toBeUndefined();
    expect(htmlAttribute(rows[0], 'class')).toBeUndefined();
  });

  it('chains several combinators and unions selector groups in document order', () => {
    const root = parseHtml(
      '<div class="lista"><section><table class="t"><tbody><tr><td>1</td></tr><tr><td>2</td></tr></tbody></table></section></div>' +
        '<p class="x">p</p><div class="lista"><span><table class="t"><tr><td>3</td></tr></table></span></div>',
    );

    expect(selectAll(root, 'div table tr').map(htmlText)).toEqual(['1', '2', '3']);
    expect(selectAll(root, '.lista section .t td').map(htmlText)).toEqual(['1', '2']);
    expect(selectAll(root, 'div > section > table td').map(htmlText)).toEqual(['1', '2']);
    expect(selectAll(root, '.lista > span table td, p.x').map(htmlText)).toEqual(['p', '3']);
    expect(selectAll(selectFirst(root, 'div')!, 'div')).toEqual([]);
    expect(htmlText(selectFirst(root, 'div  >  section td'))).toBe('1');
    expect(() => selectAll(root, 'div + p')).toThrow(SyntaxError);
    expect(() => selectAll(root, 'div >')).toThrow(SyntaxError);
    expect(() => selectAll(root, 'td[align="x"')).toThrow(SyntaxError);
  });

  it('decodes text like Jsoup, ignoring scripts, styles and comments', () => {
    const root = parseHtml(
      '<!doctype html><title>A &amp; B</title><!-- <p class="x">hidden</p> -->' +
        '<script>if (a < b) document.write("<p class=x>")</script><style>p{}</style>' +
        '<p class="x">Resumo&nbsp;\n  &#8220;longo&#8221; &atilde;</p><div>bloco</div>',
    );

    expect(selectAll(root, '.x').map(htmlText)).toEqual(['Resumo “longo” ã']);
    expect(htmlText(root)).toBe('A & B Resumo “longo” ã bloco');
    expect(htmlText(undefined)).toBe('');
  });
});
