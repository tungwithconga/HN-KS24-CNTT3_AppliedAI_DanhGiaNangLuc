package vn.rikkei.libra.loan;

import java.time.LocalDate;

/** Một phần tử của GET /api/readers/{email}/loans. lateFee = overdueDays x 5.000 đồng. */
public record ReaderLoanResponse(Long id, Long bookId, String bookTitle,
                                 LocalDate borrowedAt, LocalDate dueDate, LocalDate returnedAt,
                                 Integer renewCount, LoanStatus status, long overdueDays, long lateFee) {
}
