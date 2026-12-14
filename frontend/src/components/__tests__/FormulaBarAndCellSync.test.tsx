import { describe, it, expect, beforeEach, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { useSheetStore } from '../../store/useSheetStore';
import { stompClient } from '../../api/stompClient';
import { FormulaBar } from '../FormulaBar';
import { Toolbar } from '../Toolbar';
import { HandRolledGrid } from '../HandRolledGrid';
import { COL_HEADER_HEIGHT, COL_WIDTH, ROW_HEADER_WIDTH, ROW_HEIGHT } from '../../utils/gridLayout';

describe('FormulaBar, Cell inline sync, and HandRolledGrid navigation', () => {
  beforeEach(() => {
    useSheetStore.setState({
      sheetId: '00000000-0000-0000-0000-000000000001',
      replicaId: '11111111-1111-1111-1111-111111111111',
      rows: Array.from({ length: 30 }, (_, i) => ({
        id: `11111111-1111-1111-1111-${i.toString(16).padStart(12, '0')}`,
        key: `r${i.toString().padStart(3, '0')}`,
      })),
      cols: Array.from({ length: 12 }, (_, i) => ({
        id: `22222222-2222-2222-2222-${i.toString(16).padStart(12, '0')}`,
        key: `c${i.toString().padStart(3, '0')}`,
      })),
      cells: {},
      optimisticRollbacks: {},
      focusedCellId: null,
      draftEdits: {},
      historyMode: false,
      historyCells: {},
      presenceUsers: {},
      presenceByCell: {},
    });
  });

  it('displays focused cell A1 ref and syncs FormulaBar edits cleanly through shared commitEdit path without stealing focus', () => {
    const sendSpy = vi.spyOn(stompClient, 'sendOp').mockImplementation(() => {});

    render(
      <>
        <FormulaBar />
        <HandRolledGrid />
      </>
    );

    const refBox = screen.getByTestId('formula-cell-ref');
    const formulaInput = screen.getByTestId('formula-bar-input') as HTMLInputElement;
    expect(refBox.textContent).toBe('—');
    expect(formulaInput.disabled).toBe(true);

    // Select B3 (rowIndex=2, colIndex=1)
    const { rows, cols } = useSheetStore.getState();
    const cellB3Id = `${rows[2].id}:${cols[1].id}`;
    const cellB3 = document.querySelector(`[data-cell-id="${cellB3Id}"]`) as HTMLElement;
    expect(cellB3).toBeTruthy();

    fireEvent.click(cellB3);
    expect(refBox.textContent).toBe('B3');
    expect(formulaInput.disabled).toBe(false);

    // Focus FormulaBar and type — focus must stay on FormulaBar while Cell renders live draft
    formulaInput.focus();
    expect(document.activeElement).toBe(formulaInput);
    fireEvent.change(formulaInput, { target: { value: 'FormulaVal' } });

    expect(document.activeElement).toBe(formulaInput);
    expect(useSheetStore.getState().draftEdits[cellB3Id]).toBe('FormulaVal');
    const inlineInput = cellB3.querySelector('input') as HTMLInputElement;
    expect(inlineInput).toBeTruthy();
    expect(inlineInput.value).toBe('FormulaVal');

    // Press Enter in FormulaBar -> commits single op via shared path and clears draft
    fireEvent.keyDown(formulaInput, { key: 'Enter' });
    expect(sendSpy).toHaveBeenCalledTimes(1);
    expect(useSheetStore.getState().cells[cellB3Id]?.value).toBe('FormulaVal');
    expect(useSheetStore.getState().draftEdits[cellB3Id]).toBeUndefined();
    expect(formulaInput.value).toBe('FormulaVal');

    // Now edit inline inside Cell -> FormulaBar mirrors live draft immediately
    fireEvent.doubleClick(cellB3);
    const reopenedInline = cellB3.querySelector('input') as HTMLInputElement;
    fireEvent.change(reopenedInline, { target: { value: 'InlineEdited' } });
    expect(formulaInput.value).toBe('InlineEdited');

    // Commit via inline Enter -> commits once more (total 2) and updates FormulaBar to next cell (B4)
    fireEvent.keyDown(reopenedInline, { key: 'Enter' });
    expect(sendSpy).toHaveBeenCalledTimes(2);
    expect(useSheetStore.getState().cells[cellB3Id]?.value).toBe('InlineEdited');
    expect(refBox.textContent).toBe('B4');

    sendSpy.mockRestore();
  });

  it('auto-scrolls HandRolledGrid across sticky header boundaries when navigating with arrow keys', () => {
    render(<HandRolledGrid />);
    const grid = screen.getByTestId('hand-rolled-grid');

    // Simulate realistic scroll viewport dimensions (500x300)
    Object.defineProperty(grid, 'clientWidth', { configurable: true, value: 500 });
    Object.defineProperty(grid, 'clientHeight', { configurable: true, value: 300 });

    const { rows, cols } = useSheetStore.getState();
    // Focus cell at row 15, col 6 (outside 500x300 viewport from scroll 0,0)
    const farCellId = `${rows[15].id}:${cols[6].id}`;
    const cell0Id = `${rows[0].id}:${cols[0].id}`;
    const cell0 = document.querySelector(`[data-cell-id="${cell0Id}"]`) as HTMLElement;
    fireEvent.click(cell0);

    // Move right 6 times and down 15 times via keyboard
    for (let c = 0; c < 6; c++) {
      const currentEl = document.querySelector(`[data-cell-id="${useSheetStore.getState().focusedCellId}"]`) as HTMLElement;
      fireEvent.keyDown(currentEl, { key: 'ArrowRight' });
    }
    for (let r = 0; r < 15; r++) {
      const currentEl = document.querySelector(`[data-cell-id="${useSheetStore.getState().focusedCellId}"]`) as HTMLElement;
      fireEvent.keyDown(currentEl, { key: 'ArrowDown' });
    }

    expect(useSheetStore.getState().focusedCellId).toBe(farCellId);
    expect(grid.scrollTop).toBe(COL_HEADER_HEIGHT + 16 * ROW_HEIGHT - 300);
    expect(grid.scrollLeft).toBe(ROW_HEADER_WIDTH + 7 * COL_WIDTH - 500);
    const farCell = document.querySelector(`[data-cell-id="${farCellId}"]`);
    expect(farCell).toBeTruthy();

    // Clicking headers visually highlights only without altering row/col counts
    const colHeader = screen.getByTestId('col-header-6');
    fireEvent.click(colHeader);
    expect(useSheetStore.getState().rows.length).toBe(30);
    expect(useSheetStore.getState().cols.length).toBe(12);
    expect(colHeader.style.backgroundColor).toBe('rgb(219, 234, 254)');
  });

  it('toggles historyMode from Toolbar View History button while formatting buttons remain no-ops', () => {
    render(<Toolbar />);
    const historyBtn = screen.getByTestId('view-history-btn');
    expect(historyBtn.textContent).toBe('View History');
    expect(useSheetStore.getState().historyMode).toBe(false);

    fireEvent.click(screen.getByTitle(/Bold/));
    expect(useSheetStore.getState().historyMode).toBe(false);

    fireEvent.click(historyBtn);
    expect(useSheetStore.getState().historyMode).toBe(true);
    expect(historyBtn.textContent).toBe('Exit History');

    fireEvent.click(historyBtn);
    expect(useSheetStore.getState().historyMode).toBe(false);
  });
});
