package vn.rikkei.libra.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.rikkei.libra.book.Book;
import vn.rikkei.libra.book.BookRepository;
import vn.rikkei.libra.common.BadRequestException;
import vn.rikkei.libra.common.BusinessException;
import vn.rikkei.libra.common.ResourceNotFoundException;

@Service
@Transactional
public class LoanService {

    /** Mỗi lượt mượn được giữ sách 14 ngày. */
    public static final int LOAN_DAYS = 14;
    /** Mỗi lần gia hạn cộng thêm 7 ngày, tối đa 2 lần. */
    public static final int RENEW_DAYS = 7;
    public static final int MAX_RENEWS = 2;
    /** Phí trễ hạn mỗi ngày (đồng). */
    public static final long LATE_FEE_PER_DAY = 5_000L;

    private final LoanRepository loanRepository;
    private final BookRepository bookRepository;

    public LoanService(LoanRepository loanRepository, BookRepository bookRepository) {
        this.loanRepository = loanRepository;
        this.bookRepository = bookRepository;
    }

    public LoanResponse borrow(CreateLoanRequest req) {
        Book book = bookRepository.findById(req.bookId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sách id=" + req.bookId()));
        if (book.getAvailableCopies() <= 0) {
            throw new BusinessException(HttpStatus.CONFLICT, "NO_COPY_AVAILABLE", "Sách đã được mượn hết");
        }
        book.setAvailableCopies(book.getAvailableCopies() - 1);
        Loan loan = new Loan();
        loan.setBook(book);
        loan.setReaderEmail(req.readerEmail().trim().toLowerCase());
        LocalDate today = LocalDate.now();
        loan.setBorrowedAt(today);
        loan.setDueDate(today.plusDays(LOAN_DAYS));
        return LoanResponse.from(loanRepository.save(loan));
    }

    public LoanResponse returnBook(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        loan.setReturnedAt(LocalDate.now());
        Book book = loan.getBook();
        book.setAvailableCopies(book.getAvailableCopies() + 1);
        return LoanResponse.from(loan);
    }

    /**
     * Gia hạn: kiểm tra lần lượt 404 -> ALREADY_RETURNED -> OVERDUE -> RENEW_LIMIT.
     */
    public LoanResponse renew(Long loanId) {
        Loan loan = loanRepository.findById(loanId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt mượn id=" + loanId));
        if (loan.getReturnedAt() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "ALREADY_RETURNED", "Lượt mượn này đã trả sách");
        }
        if (loan.getDueDate().isBefore(LocalDate.now())) {
            throw new BusinessException(HttpStatus.CONFLICT, "OVERDUE", "Lượt mượn đã quá hạn, không thể gia hạn");
        }
        int renewCount = loan.getRenewCount() == null ? 0 : loan.getRenewCount();
        if (renewCount >= MAX_RENEWS) {
            throw new BusinessException(HttpStatus.CONFLICT, "RENEW_LIMIT", "Đã gia hạn tối đa " + MAX_RENEWS + " lần");
        }
        loan.setDueDate(loan.getDueDate().plusDays(RENEW_DAYS));
        loan.setRenewCount(renewCount + 1);
        return LoanResponse.from(loan);
    }

    /**
     * Lượt mượn của một bạn đọc, sắp theo dueDate rồi id; status null là không lọc.
     */
    @Transactional(readOnly = true)
    public List<ReaderLoanResponse> findByReader(String email, String status) {
        LoanStatus filter = parseStatus(status);
        LocalDate today = LocalDate.now();
        String normalized = email == null ? "" : email.trim();
        return loanRepository.findByReaderWithBook(normalized).stream()
                .map(l -> toReaderLoan(l, today))
                .filter(r -> filter == null || r.status() == filter)
                .toList();
    }

    private static LoanStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return LoanStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("status chỉ nhận ACTIVE, OVERDUE hoặc RETURNED");
        }
    }

    static ReaderLoanResponse toReaderLoan(Loan l, LocalDate today) {
        LoanStatus status;
        long overdueDays;
        if (l.getReturnedAt() != null) {
            status = LoanStatus.RETURNED;
            overdueDays = Math.max(0, ChronoUnit.DAYS.between(l.getDueDate(), l.getReturnedAt()));
        } else if (l.getDueDate().isBefore(today)) {
            status = LoanStatus.OVERDUE;
            overdueDays = ChronoUnit.DAYS.between(l.getDueDate(), today);
        } else {
            status = LoanStatus.ACTIVE;
            overdueDays = 0;
        }
        return new ReaderLoanResponse(l.getId(), l.getBook().getId(), l.getBook().getTitle(),
                l.getBorrowedAt(), l.getDueDate(), l.getReturnedAt(),
                l.getRenewCount() == null ? 0 : l.getRenewCount(),
                status, overdueDays, overdueDays * LATE_FEE_PER_DAY);
    }
}
