package com.example.valueinsoftbackend.Service.openitems;

import com.example.valueinsoftbackend.DatabaseRequests.DbApOpenItem;
import com.example.valueinsoftbackend.ExceptionPack.ApiException;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsWriteModels.NoteCreateCommand;
import com.example.valueinsoftbackend.Model.OpenItems.OpenItemsWriteModels.NoteLock;
import com.example.valueinsoftbackend.Service.finance.FinanceOperationalPostingService;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static java.math.BigDecimal.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApDebitNoteServiceTest {
    private final DbApOpenItem repository = mock(DbApOpenItem.class);
    private final FinanceOperationalPostingService finance = mock(FinanceOperationalPostingService.class);
    private final ApDebitNoteService service = new ApDebitNoteService(repository, mock(ApOpenItemService.class), finance);
    private final NoteCreateCommand command = new NoteCreateCommand(1, 2, "return", "SUPPLIER_RETURN",
            3L, "LE", TEN, "return-3", null);

    @Test
    void linkedNoteReusesOriginalPostingAndRejectsSecondNote() {
        var posting = new DbApOpenItem.ReturnPosting(UUID.randomUUID(), UUID.randomUUID());
        when(repository.lockSupplierReturn(7, command)).thenReturn(posting);
        when(repository.getCompanyCurrency(7)).thenReturn("le");
        when(repository.createDebitNote(7, command, "owner")).thenReturn(4L);
        assertEquals(4L, service.create(7, command, "owner").noteId());
        verify(repository).setDebitNotePostingReferences(7, 4L, posting.requestId(), posting.journalId());
        when(repository.hasReturnNote(7, 3L)).thenReturn(true);
        assertThrows(ApiException.class, () -> service.create(7, command, "owner"));
        verify(repository, times(1)).createDebitNote(7, command, "owner");
        verifyNoInteractions(finance);
    }

    @Test
    void reversingLinkedNoteLeavesPhysicalReturnPosted() {
        when(repository.findDebitNoteForUpdate(7, 4L)).thenReturn(new NoteLock(4L, 1, 2, "LE", TEN, ZERO, TEN, "OPEN"));
        when(repository.isReturnNote(7, 4L)).thenReturn(true);
        assertThrows(ApiException.class, () -> service.reverse(7, 2, 4L, "owner"));
        service.reverse(7, 1, 4L, "owner");
        verify(repository).markDebitNoteReversed(7, 4L, "owner");
        verifyNoInteractions(finance);
    }
}
