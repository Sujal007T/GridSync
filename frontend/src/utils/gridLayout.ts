export const ROW_HEIGHT = 25;
export const COL_WIDTH = 100;
export const ROW_HEADER_WIDTH = 48;
export const COL_HEADER_HEIGHT = 26;
export const OVERSCAN = 5;

/**
 * Converts a 0-based column index into Google Sheets / Excel column letters
 * (0 -> A, 25 -> Z, 26 -> AA, 27 -> AB, 701 -> ZZ, 702 -> AAA).
 */
export function columnIndexToLetter(index: number): string {
  if (!Number.isInteger(index) || index < 0) {
    return '';
  }
  let n = index;
  let label = '';
  while (n >= 0) {
    label = String.fromCharCode((n % 26) + 65) + label;
    n = Math.floor(n / 26) - 1;
  }
  return label;
}

/**
 * Formats 0-based (rowIndex, colIndex) into an A1-style reference (e.g. (6, 1) -> "B7").
 */
export function formatCellReference(rowIndex: number, colIndex: number): string {
  if (!Number.isInteger(rowIndex) || !Number.isInteger(colIndex) || rowIndex < 0 || colIndex < 0) {
    return '';
  }
  return `${columnIndexToLetter(colIndex)}${rowIndex + 1}`;
}

export interface VisibleRange {
  startRow: number;
  endRow: number;
  startCol: number;
  endCol: number;
}

/**
 * Computes virtualized row/col bounds for a viewport where sticky headers occupy
 * `headerWidth` on the left and `headerHeight` at the top inside the scroll container.
 */
export function computeVisibleRange(params: {
  scrollTop: number;
  scrollLeft: number;
  viewportWidth: number;
  viewportHeight: number;
  rowCount: number;
  colCount: number;
  rowHeight?: number;
  colWidth?: number;
  headerWidth?: number;
  headerHeight?: number;
  overscan?: number;
}): VisibleRange {
  const {
    scrollTop,
    scrollLeft,
    viewportWidth,
    viewportHeight,
    rowCount,
    colCount,
    rowHeight = ROW_HEIGHT,
    colWidth = COL_WIDTH,
    headerWidth = ROW_HEADER_WIDTH,
    headerHeight = COL_HEADER_HEIGHT,
    overscan = OVERSCAN,
  } = params;

  const contentViewportWidth = Math.max(0, viewportWidth - headerWidth);
  const contentViewportHeight = Math.max(0, viewportHeight - headerHeight);

  const startRow = rowCount === 0
    ? 0
    : Math.max(0, Math.floor(scrollTop / rowHeight) - overscan);
  const endRow = rowCount === 0
    ? -1
    : Math.min(rowCount - 1, Math.floor((scrollTop + contentViewportHeight) / rowHeight) + overscan);

  const startCol = colCount === 0
    ? 0
    : Math.max(0, Math.floor(scrollLeft / colWidth) - overscan);
  const endCol = colCount === 0
    ? -1
    : Math.min(colCount - 1, Math.floor((scrollLeft + contentViewportWidth) / colWidth) + overscan);

  return { startRow, endRow, startCol, endCol };
}

/**
 * Computes updated (scrollTop, scrollLeft) so cell (rowIndex, colIndex) is neither
 * occluded under sticky left/top headers nor clipped past the right/bottom viewport edge.
 */
export function computeFollowFocusScroll(params: {
  rowIndex: number;
  colIndex: number;
  currentScrollTop: number;
  currentScrollLeft: number;
  clientWidth: number;
  clientHeight: number;
  rowHeight?: number;
  colWidth?: number;
  headerWidth?: number;
  headerHeight?: number;
}): { scrollTop: number; scrollLeft: number } {
  const {
    rowIndex,
    colIndex,
    currentScrollTop,
    currentScrollLeft,
    clientWidth,
    clientHeight,
    rowHeight = ROW_HEIGHT,
    colWidth = COL_WIDTH,
    headerWidth = ROW_HEADER_WIDTH,
    headerHeight = COL_HEADER_HEIGHT,
  } = params;

  // Cell coordinates inside the full scrollable canvas (offset by the sticky headers)
  const cellTop = headerHeight + rowIndex * rowHeight;
  const cellBottom = cellTop + rowHeight;
  const cellLeft = headerWidth + colIndex * colWidth;
  const cellRight = cellLeft + colWidth;

  let nextScrollTop = currentScrollTop;
  let nextScrollLeft = currentScrollLeft;

  const visibleTop = currentScrollTop + headerHeight;
  const visibleBottom = currentScrollTop + clientHeight;
  if (cellTop < visibleTop) {
    nextScrollTop = cellTop - headerHeight;
  } else if (cellBottom > visibleBottom) {
    nextScrollTop = Math.max(0, cellBottom - clientHeight);
  }

  const visibleLeft = currentScrollLeft + headerWidth;
  const visibleRight = currentScrollLeft + clientWidth;
  if (cellLeft < visibleLeft) {
    nextScrollLeft = cellLeft - headerWidth;
  } else if (cellRight > visibleRight) {
    nextScrollLeft = Math.max(0, cellRight - clientWidth);
  }

  return { scrollTop: nextScrollTop, scrollLeft: nextScrollLeft };
}
