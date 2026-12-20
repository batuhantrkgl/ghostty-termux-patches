package com.termux.view;

import com.termux.view.textselection.TextSelectionCursorController;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;

public class TextSelectionCursorControllerTest {

    @Test
    public void dragEndHandleRightAndDown_expandsSelection() {
        int[] r = TextSelectionCursorController.clampSelection(
            false, 12, 5, 3, 2, 6, 2, 80, 0, 23);
        assertArrayEquals(new int[]{3, 2, 12, 5}, r);
    }

    @Test
    public void dragStartHandleLeftAndUp_expandsSelection() {
        int[] r = TextSelectionCursorController.clampSelection(
            true, 1, 0, 5, 3, 10, 4, 80, 0, 23);
        assertArrayEquals(new int[]{1, 0, 10, 4}, r);
    }

    @Test
    public void dragStartHandlePastEndRow_clampsToEndRow() {
        int[] r = TextSelectionCursorController.clampSelection(
            true, 2, 9, 3, 2, 8, 5, 80, 0, 23);
        assertArrayEquals(new int[]{2, 5, 8, 5}, r);
    }

    @Test
    public void dragStartHandlePastEndColOnSameRow_clampsToEndCol() {
        int[] r = TextSelectionCursorController.clampSelection(
            true, 20, 4, 2, 4, 7, 4, 80, 0, 23);
        assertArrayEquals(new int[]{7, 4, 7, 4}, r);
    }

    @Test
    public void dragEndHandleBeforeStartRow_clampsToStartRow() {
        int[] r = TextSelectionCursorController.clampSelection(
            false, 15, 1, 5, 4, 10, 6, 80, 0, 23);
        assertArrayEquals(new int[]{5, 4, 15, 4}, r);
    }

    @Test
    public void dragEndHandleBeforeStartColOnSameRow_clampsToStartCol() {
        int[] r = TextSelectionCursorController.clampSelection(
            false, 2, 4, 5, 4, 10, 4, 80, 0, 23);
        assertArrayEquals(new int[]{5, 4, 5, 4}, r);
    }

    @Test
    public void dragOutOfBoundsNegativeAndOverflow_clampsToGhosttyGrid() {
        int[] start = TextSelectionCursorController.clampSelection(
            true, -5, -10, 5, 5, 10, 10, 80, 0, 23);
        assertArrayEquals(new int[]{0, 0, 10, 10}, start);

        int[] end = TextSelectionCursorController.clampSelection(
            false, 999, 999, 5, 5, 10, 10, 80, 0, 23);
        assertArrayEquals(new int[]{5, 5, 79, 23}, end);
    }

    @Test
    public void dragWithScrollbackNegativeMinY_allowsNegativeRows() {
        int[] r = TextSelectionCursorController.clampSelection(
            true, 0, -50, 2, 0, 10, 2, 80, -100, 23);
        assertArrayEquals(new int[]{0, -50, 10, 2}, r);
    }

    @Test
    public void degenerateColsAndBounds_doNotCrash() {
        int[] r = TextSelectionCursorController.clampSelection(
            false, 5, 5, 0, 0, 0, 0, 0, 5, 0);
        assertArrayEquals(new int[]{0, 0, 0, 0}, r);
    }
}
