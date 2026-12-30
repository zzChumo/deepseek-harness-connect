package androidx.compose.foundation.text.selection;

import androidx.collection.LongIntMap;
import androidx.collection.LongObjectMap;
import androidx.collection.LongObjectMapKt;
import androidx.collection.MutableLongObjectMap;
import androidx.compose.foundation.internal.InlineClassHelperKt;
import kotlin.NoWhenBranchMatchedException;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

import java.util.List;
import java.util.NoSuchElementException;

/**
 * Desktop runtime override for Compose Multiplatform 1.11.1's {@code MultiSelectionLayout}.
 *
 * <p>In upstream {@code foundation-desktop-1.11.1.jar}, dragging inside a multi-line {@code Text}
 * inside a multi-widget {@code SelectionContainer} (e.g. {@code MarkdownText} paragraphs, lists,
 * quotes, or tables) can move the pointer past the left ({@code x < 0}) or right ({@code x > width})
 * edge while remaining vertically within that {@code Text}. {@code MultiWidgetSelectionDelegateKt}
 * computes {@code resolve2dDirection(BEFORE/AFTER, ON) = BEFORE/AFTER}, which sets {@code endSlot}
 * to {@code 2k} or {@code 2k + 2} (so {@code MultiSelectionLayout.crossStatus} reports
 * {@code CROSSED} or {@code NOT_CROSSED}), even though {@code startOrEndSlotToIndex} maps both slots
 * back to the same {@code SelectableInfo} whose {@code getOffsetForPosition} ignores horizontal
 * bounds and returns the offset on the dragged line. That produces a miss-crossed single-widget
 * {@link Selection} and crashes in {@code createSubSelections} with
 * {@code IllegalStateException: unexpectedly miss-crossed selection}.
 *
 * <p>This override preserves the exact JVM ABI of {@code MultiSelectionLayout} (which contains no
 * Kotlin value-class mangled method names and is only constructed by {@code SelectionLayoutBuilder})
 * while fixing both sides of the mismatch:
 * <ol>
 *   <li>{@link #getCrossStatus()} derives crossing status from {@code SelectableInfo.getRawCrossStatus()}
 *       whenever {@code startSlot} and {@code endSlot} resolve to the same {@code SelectableInfo},
 *       while keeping {@link #startOrEndSlotToIndex(int, boolean)} anchored to the pure slot order
 *       and safely mapping collapsed gap slots (including {@code 2 * infoList.size()}) without
 *       {@link IndexOutOfBoundsException}.</li>
 *   <li>{@link #createSubSelections(Selection)} defensively normalizes {@code handlesCrossed} when
 *       anchor ordering disagrees with the flag, and builds multi-widget sub-selections directly
 *       from the anchor selectable indices so sub-selections cannot be truncated or misaligned with
 *       {@link SelectionAdjustment} outputs.</li>
 * </ol>
 */
final class MultiSelectionLayout implements SelectionLayout {
    private final LongIntMap selectableIdToInfoListIndex;
    private final List<SelectableInfo> infoList;
    private final int startSlot;
    private final int endSlot;
    private final boolean isStartHandle;
    private final Selection previousSelection;

    public MultiSelectionLayout(
            LongIntMap selectableIdToInfoListIndex,
            List<SelectableInfo> infoList,
            int startSlot,
            int endSlot,
            boolean isStartHandle,
            Selection previousSelection
    ) {
        this.selectableIdToInfoListIndex = selectableIdToInfoListIndex;
        this.infoList = infoList;
        this.startSlot = startSlot;
        this.endSlot = endSlot;
        this.isStartHandle = isStartHandle;
        this.previousSelection = previousSelection;
        if (this.infoList.size() <= 1) {
            InlineClassHelperKt.throwIllegalStateException(
                    "MultiSelectionLayout requires an infoList size greater than 1, was "
                            + this.infoList.size() + "."
            );
        }
    }

    public final LongIntMap getSelectableIdToInfoListIndex() {
        return selectableIdToInfoListIndex;
    }

    public final List<SelectableInfo> getInfoList() {
        return infoList;
    }

    @Override
    public int getStartSlot() {
        return startSlot;
    }

    @Override
    public int getEndSlot() {
        return endSlot;
    }

    @Override
    public boolean isStartHandle() {
        return isStartHandle;
    }

    @Override
    public Selection getPreviousSelection() {
        return previousSelection;
    }

    @Override
    public int getSize() {
        return infoList.size();
    }

    /**
     * Pure slot-based crossing status (matching current AOSP {@code SelectionLayout.kt}): equal
     * slots are always {@link CrossStatus#COLLAPSED} without indexing {@code infoList[startSlot / 2]},
     * which would throw {@link IndexOutOfBoundsException} when both slots equal {@code 2 * size}.
     */
    private CrossStatus slotCrossStatus() {
        if (startSlot < endSlot) {
            return CrossStatus.NOT_CROSSED;
        }
        if (startSlot > endSlot) {
            return CrossStatus.CROSSED;
        }
        return CrossStatus.COLLAPSED;
    }

    @Override
    public CrossStatus getCrossStatus() {
        int startIndex = startOrEndSlotToIndex(startSlot, true);
        int endIndex = startOrEndSlotToIndex(endSlot, false);
        if (startIndex == endIndex) {
            return infoList.get(startIndex).getRawCrossStatus();
        }
        return slotCrossStatus();
    }

    @Override
    public SelectableInfo getStartInfo() {
        return infoList.get(startOrEndSlotToIndex(startSlot, true));
    }

    @Override
    public SelectableInfo getEndInfo() {
        return infoList.get(startOrEndSlotToIndex(endSlot, false));
    }

    @Override
    public SelectableInfo getCurrentInfo() {
        return isStartHandle ? getStartInfo() : getEndInfo();
    }

    @Override
    public SelectableInfo getFirstInfo() {
        return getCrossStatus() == CrossStatus.CROSSED ? getEndInfo() : getStartInfo();
    }

    @Override
    public SelectableInfo getLastInfo() {
        return getCrossStatus() == CrossStatus.CROSSED ? getStartInfo() : getEndInfo();
    }

    @Override
    public void forEachMiddleInfo(Function1<? super SelectableInfo, Unit> block) {
        int firstIndex = getInfoListIndexBySelectableId(getFirstInfo().getSelectableId());
        int lastIndex = getInfoListIndexBySelectableId(getLastInfo().getSelectableId());
        if (firstIndex + 1 >= lastIndex) {
            return;
        }
        for (int i = firstIndex + 1; i < lastIndex; i++) {
            block.invoke(infoList.get(i));
        }
    }

    @Override
    public boolean shouldRecomputeSelection(SelectionLayout other) {
        if (previousSelection == null
                || other == null
                || !(other instanceof MultiSelectionLayout)) {
            return true;
        }
        MultiSelectionLayout otherMulti = (MultiSelectionLayout) other;
        return isStartHandle != otherMulti.isStartHandle
                || startSlot != otherMulti.startSlot
                || endSlot != otherMulti.endSlot
                || shouldAnyInfoRecomputeSelection(otherMulti);
    }

    private boolean shouldAnyInfoRecomputeSelection(MultiSelectionLayout other) {
        if (getSize() != other.getSize()) {
            return true;
        }
        for (int i = 0; i < infoList.size(); i++) {
            if (infoList.get(i).shouldRecomputeSelection(other.infoList.get(i))) {
                return true;
            }
        }
        return false;
    }

    @Override
    public LongObjectMap<Selection> createSubSelections(Selection selection) {
        long startId = selection.getStart().getSelectableId();
        long endId = selection.getEnd().getSelectableId();
        if (startId == endId) {
            int startOffset = selection.getStart().getOffset();
            int endOffset = selection.getEnd().getOffset();
            boolean crossed = selection.getHandlesCrossed();
            boolean invalidCrossed =
                    (crossed && startOffset < endOffset) || (!crossed && startOffset > endOffset);
            Selection normalized = invalidCrossed
                    ? new Selection(selection.getStart(), selection.getEnd(), startOffset > endOffset)
                    : selection;
            return LongObjectMapKt.longObjectMapOf(
                    normalized.getStart().getSelectableId(),
                    normalized
            );
        }

        int startIndex = getInfoListIndexBySelectableId(startId);
        int endIndex = getInfoListIndexBySelectableId(endId);
        boolean trulyCrossed = startIndex > endIndex;
        Selection normalizedSelection = selection.getHandlesCrossed() == trulyCrossed
                ? selection
                : new Selection(selection.getStart(), selection.getEnd(), trulyCrossed);

        int firstIndex = trulyCrossed ? endIndex : startIndex;
        int lastIndex = trulyCrossed ? startIndex : endIndex;
        Selection.AnchorInfo firstAnchor = trulyCrossed
                ? normalizedSelection.getEnd()
                : normalizedSelection.getStart();
        Selection.AnchorInfo lastAnchor = trulyCrossed
                ? normalizedSelection.getStart()
                : normalizedSelection.getEnd();

        MutableLongObjectMap<Selection> subSelections = LongObjectMapKt.mutableLongObjectMapOf();
        for (int i = firstIndex; i <= lastIndex; i++) {
            SelectableInfo info = infoList.get(i);
            int textLength = info.getTextLength();
            int minOffset = (i == firstIndex)
                    ? Math.max(0, Math.min(firstAnchor.getOffset(), textLength))
                    : 0;
            int maxOffset = (i == lastIndex)
                    ? Math.max(0, Math.min(lastAnchor.getOffset(), textLength))
                    : textLength;
            createAndPutSubSelection(subSelections, normalizedSelection, info, minOffset, maxOffset);
        }
        return subSelections;
    }

    private void createAndPutSubSelection(
            MutableLongObjectMap<Selection> subSelections,
            Selection selection,
            SelectableInfo info,
            int minOffset,
            int maxOffset
    ) {
        Selection subSelection = selection.getHandlesCrossed()
                ? info.makeSingleLayoutSelection(maxOffset, minOffset)
                : info.makeSingleLayoutSelection(minOffset, maxOffset);
        if (minOffset > maxOffset) {
            InlineClassHelperKt.throwIllegalStateException(
                    "minOffset should be less than or equal to maxOffset: " + subSelection
            );
        }
        subSelections.put(info.getSelectableId(), subSelection);
    }

    @Override
    public String toString() {
        StringBuilder infos = new StringBuilder();
        infos.append("[\n\t");
        for (int i = 0; i < infoList.size(); i++) {
            if (i > 0) {
                infos.append(",\n\t");
            }
            infos.append(i + 1).append(": ").append(infoList.get(i));
        }
        infos.append("\n]");
        return "SelectionLayout(isStartHandle=" + isStartHandle
                + ", startPosition=(" + ((startSlot + 1) / 2f) + ")"
                + ", endPosition=(" + ((endSlot + 1) / 2f) + ")"
                + ", crossed=" + getCrossStatus()
                + ", infos=" + infos + ")";
    }

    private int startOrEndSlotToIndex(int slot, boolean isStartSlot) {
        int index;
        switch (slotCrossStatus()) {
            case COLLAPSED:
                // Map collapsed gap slots to the preceding selectable (matching AOSP), keeping
                // slot 0 at index 0 and slot 2*size at index size-1.
                index = slotToIndex(slot, slot == 0);
                break;
            case NOT_CROSSED:
                index = slotToIndex(slot, isStartSlot);
                break;
            case CROSSED:
                index = slotToIndex(slot, !isStartSlot);
                break;
            default:
                throw new NoWhenBranchMatchedException();
        }
        return Math.max(0, Math.min(infoList.size() - 1, index));
    }

    private int slotToIndex(int slot, boolean isMinimumSlot) {
        return (slot - (isMinimumSlot ? 0 : 1)) / 2;
    }

    private int getInfoListIndexBySelectableId(long id) {
        try {
            return selectableIdToInfoListIndex.get(id);
        } catch (NoSuchElementException e) {
            throw new IllegalStateException("Invalid selectableId: " + id, e);
        }
    }
}
