import React, { useEffect, useMemo, useRef, useState } from 'react';
import { useSheetStore } from '../store/useSheetStore';
import {
  COL_HEADER_HEIGHT,
  COL_WIDTH,
  OVERSCAN,
  ROW_HEADER_WIDTH,
  ROW_HEIGHT,
  columnIndexToLetter,
  computeFollowFocusScroll,
  computeVisibleRange,
} from '../utils/gridLayout';
import { Cell } from './Cell';

type SelectedHeader = { type: 'row' | 'col'; index: number } | null;

export const HandRolledGrid: React.FC = () => {
  const rows = useSheetStore((state) => state.rows);
  const cols = useSheetStore((state) => state.cols);
  const focusedCellId = useSheetStore((state) => state.focusedCellId);

  const containerRef = useRef<HTMLDivElement>(null);

  const [scrollTop, setScrollTop] = useState(0);
  const [scrollLeft, setScrollLeft] = useState(0);

  const [viewportWidth, setViewportWidth] = useState(800);
  const [viewportHeight, setViewportHeight] = useState(600);
  // CSS-only visual highlight when clicking a row number or column letter (no structural ops)
  const [selectedHeader, setSelectedHeader] = useState<SelectedHeader>(null);

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;

    const updateSize = () => {
      if (el.clientWidth > 0 && el.clientHeight > 0) {
        setViewportWidth(el.clientWidth);
        setViewportHeight(el.clientHeight);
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

  const activeIndices = useMemo(() => {
    if (!focusedCellId) return { rIndex: -1, cIndex: -1 };
    const [rowId, colId] = focusedCellId.split(':');
    return {
      rIndex: rows.findIndex((r) => r.id === rowId),
      cIndex: cols.findIndex((c) => c.id === colId),
    };
  }, [focusedCellId, rows, cols]);

  // Scroll to follow focus mechanism (accounting for fixed ROW_HEADER_WIDTH & COL_HEADER_HEIGHT)
  useEffect(() => {
    const el = containerRef.current;
    if (!focusedCellId || !el) return;

    const { rIndex, cIndex } = activeIndices;
    if (rIndex === -1 || cIndex === -1) return;

    const { scrollTop: newScrollTop, scrollLeft: newScrollLeft } = computeFollowFocusScroll({
      rowIndex: rIndex,
      colIndex: cIndex,
      currentScrollTop: el.scrollTop,
      currentScrollLeft: el.scrollLeft,
      clientWidth: el.clientWidth || viewportWidth,
      clientHeight: el.clientHeight || viewportHeight,
    });

    if (newScrollTop !== el.scrollTop || newScrollLeft !== el.scrollLeft) {
      el.scrollTop = newScrollTop;
      el.scrollLeft = newScrollLeft;
      // Update React state immediately so the newly scrolled window mounts before browser paint,
      // allowing the newly mounted Cell to grab focus in its useEffect.
      setScrollTop(newScrollTop);
      setScrollLeft(newScrollLeft);
    }
  }, [focusedCellId, activeIndices, viewportWidth, viewportHeight]);

  const onScroll = (e: React.UIEvent<HTMLDivElement>) => {
    setScrollTop(e.currentTarget.scrollTop);
    setScrollLeft(e.currentTarget.scrollLeft);
  };

  const { startRow, endRow, startCol, endCol } = computeVisibleRange({
    scrollTop,
    scrollLeft,
    viewportWidth,
    viewportHeight,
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
        key={`col-header-${c}`}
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
        key={`row-header-${r}`}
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

  const visibleCells = [];
  for (let r = startRow; r <= endRow; r++) {
    for (let c = startCol; c <= endCol; c++) {
      const row = rows[r];
      const col = cols[c];
      visibleCells.push(
        <Cell
          key={`${row.id}:${col.id}`}
          rowId={row.id}
          colId={col.id}
          style={{
            position: 'absolute',
            top: r * ROW_HEIGHT,
            left: c * COL_WIDTH,
            width: COL_WIDTH,
            height: ROW_HEIGHT,
          }}
        />
      );
    }
  }

  const totalCanvasWidth = cols.length * COL_WIDTH;
  const totalCanvasHeight = rows.length * ROW_HEIGHT;

  return (
    <div
      ref={containerRef}
      data-testid="hand-rolled-grid"
      onScroll={onScroll}
      style={{
        width: '100%',
        height: '100%',
        overflow: 'auto',
        position: 'relative',
        backgroundColor: '#ffffff',
      }}
    >
      <div
        style={{
          width: ROW_HEADER_WIDTH + totalCanvasWidth,
          height: COL_HEADER_HEIGHT + totalCanvasHeight,
          position: 'relative',
        }}
      >
        {/* Sticky Top Column Header Bar */}
        <div
          data-testid="column-header-bar"
          style={{
            position: 'sticky',
            top: 0,
            left: 0,
            width: ROW_HEADER_WIDTH + totalCanvasWidth,
            height: COL_HEADER_HEIGHT,
            display: 'flex',
            zIndex: 4,
          }}
        >
          {/* Sticky Top-Left Corner Box */}
          <div
            data-testid="grid-corner-header"
            onClick={() => setSelectedHeader(null)}
            style={{
              position: 'sticky',
              left: 0,
              width: ROW_HEADER_WIDTH,
              height: COL_HEADER_HEIGHT,
              flexShrink: 0,
              backgroundColor: '#f8f9fa',
              borderRight: '1px solid #dadce0',
              borderBottom: '1px solid #dadce0',
              boxSizing: 'border-box',
              zIndex: 5,
            }}
          />
          <div
            style={{
              position: 'relative',
              width: totalCanvasWidth,
              height: COL_HEADER_HEIGHT,
              flexShrink: 0,
            }}
          >
            {colHeaders}
          </div>
        </div>

        {/* Body Row: Sticky Left Row Gutter + Virtualized Cell Canvas */}
        <div
          style={{
            display: 'flex',
            width: ROW_HEADER_WIDTH + totalCanvasWidth,
            height: totalCanvasHeight,
            position: 'relative',
          }}
        >
          <div
            data-testid="row-header-gutter"
            style={{
              position: 'sticky',
              left: 0,
              width: ROW_HEADER_WIDTH,
              height: totalCanvasHeight,
              flexShrink: 0,
              zIndex: 3,
              backgroundColor: '#f8f9fa',
            }}
          >
            {rowHeaders}
          </div>

          <div
            data-testid="grid-cell-canvas"
            style={{
              position: 'relative',
              width: totalCanvasWidth,
              height: totalCanvasHeight,
              flexShrink: 0,
              zIndex: 1,
            }}
          >
            {visibleCells}
          </div>
        </div>
      </div>
    </div>
  );
};
