import { describe, it, expect } from 'vitest';
import {
  COL_HEADER_HEIGHT,
  COL_WIDTH,
  ROW_HEADER_WIDTH,
  ROW_HEIGHT,
  columnIndexToLetter,
  computeFollowFocusScroll,
  computeVisibleRange,
  formatCellReference,
} from '../gridLayout';

describe('gridLayout utilities', () => {
  it('converts 0-based column indices to Google Sheets/Excel column letters', () => {
    expect(columnIndexToLetter(0)).toBe('A');
    expect(columnIndexToLetter(25)).toBe('Z');
    expect(columnIndexToLetter(26)).toBe('AA');
    expect(columnIndexToLetter(27)).toBe('AB');
    expect(columnIndexToLetter(51)).toBe('AZ');
    expect(columnIndexToLetter(52)).toBe('BA');
    expect(columnIndexToLetter(701)).toBe('ZZ');
    expect(columnIndexToLetter(702)).toBe('AAA');
    expect(columnIndexToLetter(-1)).toBe('');
  });

  it('formats 0-based (row, col) into A1 cell references', () => {
    expect(formatCellReference(0, 0)).toBe('A1');
    expect(formatCellReference(6, 1)).toBe('B7');
    expect(formatCellReference(99, 26)).toBe('AA100');
    expect(formatCellReference(-1, 0)).toBe('');
    expect(formatCellReference(0, -1)).toBe('');
  });

  it('computes scroll-to-follow-focus avoiding sticky header occlusion and right/bottom clipping', () => {
    // Client viewport = 500x300 (effective un-occluded grid area = 452x274 after 48x26 headers)
    // Cell (0, 0) sits at content (left=48..148, top=26..51); when scroll is 0,0 it is fully visible
    expect(
      computeFollowFocusScroll({
        rowIndex: 0,
        colIndex: 0,
        currentScrollTop: 0,
        currentScrollLeft: 0,
        clientWidth: 500,
        clientHeight: 300,
      })
    ).toEqual({ scrollTop: 0, scrollLeft: 0 });

    // Scrolling forward to cell (15, 6):
    // cellBottom = 26 + 16*25 = 426 -> needs scrollTop = 426 - 300 = 126
    // cellRight = 48 + 7*100 = 748 -> needs scrollLeft = 748 - 500 = 248
    expect(
      computeFollowFocusScroll({
        rowIndex: 15,
        colIndex: 6,
        currentScrollTop: 0,
        currentScrollLeft: 0,
        clientWidth: 500,
        clientHeight: 300,
      })
    ).toEqual({ scrollTop: 126, scrollLeft: 248 });

    // Moving back to row 2, col 1 while scrolled at (126, 248):
    // cellTop = 26 + 2*25 = 76 < visibleTop (126 + 26 = 152) -> occluded under column header!
    // Must scroll up to cellTop - COL_HEADER_HEIGHT = 50 (rowIndex * ROW_HEIGHT)
    // cellLeft = 48 + 1*100 = 148 < visibleLeft (248 + 48 = 296) -> occluded under row gutter!
    // Must scroll left to cellLeft - ROW_HEADER_WIDTH = 100 (colIndex * COL_WIDTH)
    expect(
      computeFollowFocusScroll({
        rowIndex: 2,
        colIndex: 1,
        currentScrollTop: 126,
        currentScrollLeft: 248,
        clientWidth: 500,
        clientHeight: 300,
      })
    ).toEqual({
      scrollTop: 2 * ROW_HEIGHT,
      scrollLeft: 1 * COL_WIDTH,
    });
  });

  it('accounts for sticky headers when calculating visible row/col window', () => {
    const range = computeVisibleRange({
      scrollTop: 500,
      scrollLeft: 300,
      viewportWidth: ROW_HEADER_WIDTH + 400,
      viewportHeight: COL_HEADER_HEIGHT + 150,
      rowCount: 1000,
      colCount: 26,
      overscan: 2,
    });
    expect(range).toEqual({
      startRow: 18, // floor(500/25) - 2 = 18
      endRow: 28,   // floor(650/25) + 2 = 28
      startCol: 1,  // floor(300/100) - 2 = 1
      endCol: 9,    // floor(700/100) + 2 = 9
    });
  });
});
