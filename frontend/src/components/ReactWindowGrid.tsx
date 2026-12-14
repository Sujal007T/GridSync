import React, { useEffect, useMemo, useRef, useState, memo } from 'react';
import { FixedSizeGrid, type GridOnScrollProps } from 'react-window';
import { useSheetStore } from '../store/useSheetStore';
import {
  COL_HEADER_HEIGHT,
  COL_WIDTH,
  OVERSCAN,
  ROW_HEADER_WIDTH,
  ROW_HEIGHT,
  columnIndexToLetter,
  computeVisibleRange,
} from '../utils/gridLayout';
import { Cell } from './Cell';

type SelectedHeader = { type: 'row' | 'col'; index: number } | null;

interface ItemData {
  rows: { id: string; positionKey: string }[];
  cols: { id: string; positionKey: string }[];
}

// Extracted and memoized OUTSIDE the parent component so it holds a stable reference across renders.
const CellRenderer = memo(({ columnIndex, rowIndex, style, data }: {
  columnIndex: number;
  rowIndex: number;
  style: React.CSSProperties;
  data: ItemData;
}) => {
  const row = data.rows[rowIndex];
  const col = data.cols[columnIndex];
  return (
    <Cell
      rowId={row.id}
      colId={col.id}
      style={style}
    />
  );
});

export const ReactWindowGrid: React.FC = () => {
  const rows = useSheetStore((state) => state.rows);
  const cols = useSheetStore((state) => state.cols);
  const focusedCellId = useSheetStore((state) => state.focusedCellId);

  const wrapperRef = useRef<HTMLDivElement>(null);
  const gridRef = useRef<FixedSizeGrid>(null);

  const [gridViewport, setGridViewport] = useState({ width: 800, height: 600 });
  const [scrollState, setScrollState] = useState({ scrollTop: 0, scrollLeft: 0 });
  // CSS-only visual highlight when clicking a row number or column letter (no structural ops)
  const [selectedHeader, setSelectedHeader] = useState<SelectedHeader>(null);

  useEffect(() => {
    const el = wrapperRef.current;
    if (!el) return;

    const updateSize = () => {
      if (el.clientWidth > ROW_HEADER_WIDTH && el.clientHeight > COL_HEADER_HEIGHT) {
        setGridViewport({
          width: el.clientWidth - ROW_HEADER_WIDTH,
          height: el.clientHeight - COL_HEADER_HEIGHT,
        });
      }
    };
    updateSize();

    if (typeof ResizeObserver !== 'undefined') {
      const observer = new ResizeObserver(updateSize);
      observer.observe(el);
      return () => observer.disconnect();
    }
    window.addEventListener('resize', updateSize);
    return () => window.removeEventListener('resize', updateSize);
  }, []);

  const itemData = useMemo<ItemData>(() => ({
    rows: rows.map((r) => ({ id: r.id, positionKey: r.key })),
    cols: cols.map((c) => ({ id: c.id, positionKey: c.key })),
  }), [rows, cols]);

  const activeIndices = useMemo(() => {
    if (!focusedCellId) return { rIndex: -1, cIndex: -1 };
    const [rowId, colId] = focusedCellId.split(':');
    return {
      rIndex: rows.findIndex((r) => r.id === rowId),
      cIndex: cols.findIndex((c) => c.id === colId),
    };
  }, [focusedCellId, rows, cols]);

  // FixedSizeGrid's viewport origin sits strictly below COL_HEADER_HEIGHT and right of ROW_HEADER_WIDTH,
  // so scrollToItem aligns within the un-occluded cell area without hiding cells behind headers.
  useEffect(() => {
    if (!focusedCellId || !gridRef.current) return;

    const { rIndex, cIndex } = activeIndices;
    if (rIndex !== -1 && cIndex !== -1) {
      gridRef.current.scrollToItem({
        align: 'auto',
        rowIndex: rIndex,
        columnIndex: cIndex,
      });
    }
  }, [focusedCellId, activeIndices]);

  if (rows.length === 0 || cols.length === 0) return null;

  const { startRow, endRow, startCol, endCol } = computeVisibleRange({
    scrollTop: scrollState.scrollTop,
    scrollLeft: scrollState.scrollLeft,
    viewportWidth: ROW_HEADER_WIDTH + gridViewport.width,
    viewportHeight: COL_HEADER_HEIGHT + gridViewport.height,
    rowCount: rows.length,
    colCount: cols.length,
    rowHeight: ROW_HEIGHT,
    colWidth: COL_WIDTH,
    headerWidth: ROW_HEADER_WIDTH,
    headerHeight: COL_HEADER_HEIGHT,
    overscan: OVERSCAN,
  });

  const colHeaders = [];
  for (let c = startCol; c <= endCol; c++) {
    const isClicked = selectedHeader?.type === 'col' && selectedHeader.index === c;
    const isActive = activeIndices.cIndex === c;
    colHeaders.push(
      <div
        key={`rw-col-header-${c}`}
        data-testid={`col-header-${c}`}
        onClick={() =>
          setSelectedHeader((prev) =>
            prev?.type === 'col' && prev.index === c ? null : { type: 'col', index: c }
          )
        }
        style={{
          position: 'absolute',
          top: 0,
          left: c * COL_WIDTH,
          width: COL_WIDTH,
          height: COL_HEADER_HEIGHT,
          lineHeight: `${COL_HEADER_HEIGHT}px`,
          textAlign: 'center',
          fontSize: '11.5px',
          fontWeight: isClicked || isActive ? 700 : 500,
          backgroundColor: isClicked ? '#dbeafe' : isActive ? '#e6f4ea' : '#f8f9fa',
          color: isClicked ? '#1d4ed8' : isActive ? '#137333' : '#444746',
          borderRight: '1px solid #dadce0',
          borderBottom: '1px solid #dadce0',
          boxSizing: 'border-box',
          userSelect: 'none',
          cursor: 'pointer',
        }}
      >
        {columnIndexToLetter(c)}
      </div>
    );
  }

  const rowHeaders = [];
  for (let r = startRow; r <= endRow; r++) {
    const isClicked = selectedHeader?.type === 'row' && selectedHeader.index === r;
    const isActive = activeIndices.rIndex === r;
    rowHeaders.push(
      <div
        key={`rw-row-header-${r}`}
        data-testid={`row-header-${r}`}
        onClick={() =>
          setSelectedHeader((prev) =>
            prev?.type === 'row' && prev.index === r ? null : { type: 'row', index: r }
          )
        }
        style={{
          position: 'absolute',
          top: r * ROW_HEIGHT,
          left: 0,
          width: ROW_HEADER_WIDTH,
          height: ROW_HEIGHT,
          lineHeight: `${ROW_HEIGHT}px`,
          textAlign: 'center',
          fontSize: '11px',
          fontWeight: isClicked || isActive ? 700 : 500,
          backgroundColor: isClicked ? '#dbeafe' : isActive ? '#e6f4ea' : '#f8f9fa',
          color: isClicked ? '#1d4ed8' : isActive ? '#137333' : '#5f6368',
          borderRight: '1px solid #dadce0',
          borderBottom: '1px solid #dadce0',
          boxSizing: 'border-box',
          userSelect: 'none',
          cursor: 'pointer',
        }}
      >
        {r + 1}
      </div>
    );
  }

  const handleGridScroll = ({ scrollTop, scrollLeft }: GridOnScrollProps) => {
    setScrollState({ scrollTop, scrollLeft });
  };

  return (
    <div
      ref={wrapperRef}
      data-testid="react-window-grid"
      style={{
        width: '100%',
        height: '100%',
        display: 'flex',
        flexDirection: 'column',
        overflow: 'hidden',
        backgroundColor: '#ffffff',
      }}
    >
      {/* Top Row: Fixed Corner + Horizontally Synced Column Letter Header */}
      <div style={{ display: 'flex', height: COL_HEADER_HEIGHT, flexShrink: 0 }}>
        <div
          data-testid="grid-corner-header"
          onClick={() => setSelectedHeader(null)}
          style={{
            width: ROW_HEADER_WIDTH,
            height: COL_HEADER_HEIGHT,
            flexShrink: 0,
            backgroundColor: '#f8f9fa',
            borderRight: '1px solid #dadce0',
            borderBottom: '1px solid #dadce0',
            boxSizing: 'border-box',
          }}
        />
        <div
          data-testid="column-header-bar"
          style={{
            width: gridViewport.width,
            height: COL_HEADER_HEIGHT,
            overflow: 'hidden',
            position: 'relative',
            backgroundColor: '#f8f9fa',
          }}
        >
          <div
            style={{
              position: 'relative',
              width: cols.length * COL_WIDTH,
              height: COL_HEADER_HEIGHT,
              transform: `translateX(${-scrollState.scrollLeft}px)`,
            }}
          >
            {colHeaders}
          </div>
        </div>
      </div>

      {/* Bottom Row: Vertically Synced Row Number Gutter + FixedSizeGrid */}
      <div style={{ display: 'flex', flexGrow: 1, overflow: 'hidden' }}>
        <div
          data-testid="row-header-gutter"
          style={{
            width: ROW_HEADER_WIDTH,
            height: gridViewport.height,
            flexShrink: 0,
            overflow: 'hidden',
            position: 'relative',
            backgroundColor: '#f8f9fa',
          }}
        >
          <div
            style={{
              position: 'relative',
              width: ROW_HEADER_WIDTH,
              height: rows.length * ROW_HEIGHT,
              transform: `translateY(${-scrollState.scrollTop}px)`,
            }}
          >
            {rowHeaders}
          </div>
        </div>

        <FixedSizeGrid
          ref={gridRef}
          columnCount={cols.length}
          columnWidth={COL_WIDTH}
          rowCount={rows.length}
          rowHeight={ROW_HEIGHT}
          width={gridViewport.width}
          height={gridViewport.height}
          overscanRowCount={OVERSCAN}
          overscanColumnCount={OVERSCAN}
          itemData={itemData}
          onScroll={handleGridScroll}
        >
          {CellRenderer}
        </FixedSizeGrid>
      </div>
    </div>
  );
};
