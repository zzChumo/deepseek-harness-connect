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
 *       while keeping {@link #startOrEndSlotToIndex(int, boolean)} anchored to the raw slot order.</li>
 *   <li>{@link #createSubSelections(Selection)} defensively normalizes {@code handlesCrossed} when
 *       both anchors belong to the same {@code selectableId} and the flag disagrees with the anchor
 *       offsets.</li>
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
     * Original slot-based crossing status used strictly for {@link #startOrEndSlotToIndex(int, boolean)}
     * so slot-to-info mapping stays identical to upstream Compose.
     */
    private CrossStatus rawSlotCrossStatus() {
        if (startSlot < endSlot) {
            return CrossStatus.NOT_CROSSED;
        }
        if (startSlot > endSlot) {
            return CrossStatus.CROSSED;
        }
        return infoList.get(startSlot / 2).getRawCrossStatus();
    }

    @Override
    public CrossStatus getCrossStatus() {
        int startIndex = startOrEndSlotToIndex(startSlot, true);
        int endIndex = startOrEndSlotToIndex(endSlot, false);
        if (startIndex == endIndex) {
            return infoList.get(startIndex).getRawCrossStatus();
        }
        return rawSlotCrossStatus();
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
        if (selection.getStart().getSelectableId() == selection.getEnd().getSelectableId()) {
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

        MutableLongObjectMap<Selection> subSelections = LongObjectMapKt.mutableLongObjectMapOf();
        Selection.AnchorInfo firstAnchor = selection.getHandlesCrossed()
                ? selection.getEnd()
                : selection.getStart();
        SelectableInfo firstInfo = getFirstInfo();
        createAndPutSubSelection(
                subSelections,
                selection,
                firstInfo,
                firstAnchor.getOffset(),
                firstInfo.getTextLength()
        );
        forEachMiddleInfo(info -> {
            createAndPutSubSelection(subSelections, selection, info, 0, info.getTextLength());
            return Unit.INSTANCE;
        });
        Selection.AnchorInfo lastAnchor = selection.getHandlesCrossed()
                ? selection.getStart()
                : selection.getEnd();
        createAndPutSubSelection(
                subSelections,
                selection,
                getLastInfo(),
                0,
                lastAnchor.getOffset()
        );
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
        switch (rawSlotCrossStatus()) {
            case COLLAPSED:
                return slotToIndex(slot, true);
            case NOT_CROSSED:
                return slotToIndex(slot, isStartSlot);
            case CROSSED:
                return slotToIndex(slot, !isStartSlot);
            default:
                throw new NoWhenBranchMatchedException();
        }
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
