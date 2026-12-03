package vn.rikkei.libra.loan;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Test cho B1–B3 và Mục 4.2, chạy trên data.sql. @Transactional: mỗi test rollback nên không ảnh hưởng nhau.
 * Dữ liệu mẫu: loan 1 (an, ACTIVE, hạn +9), loan 2 (an, quá hạn 6 ngày), loan 3 (binh, trả muộn 4 ngày, đã gia hạn 1 lần).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class LoanFeatureTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    LoanRepository loanRepository;

    // ---- B1 ----
    @Test
    void b1_timTheoTenSachVaTacGiaKhongPhanBietHoaThuong() throws Exception {
        mvc.perform(get("/api/books").param("keyword", "holmes"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.content[0].title").value("Sherlock Holmes Toàn Tập"));
        mvc.perform(get("/api/books").param("keyword", "HAWKING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(2)))
                .andExpect(jsonPath("$.content[0].author").value("Stephen Hawking"));
    }

    // ---- B2 ----
    @Test
    void b2_hanTraLaNgayMuonCong14Ngay() throws Exception {
        LocalDate today = LocalDate.now();
        mvc.perform(post("/api/loans").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\": 3, \"readerEmail\": \"test@x.com\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.borrowedAt").value(today.toString()))
                .andExpect(jsonPath("$.dueDate").value(today.plusDays(14).toString()));
    }

    // ---- B3 ----
    @Test
    void b3_traSachLamSoBanConTang1() throws Exception {
        mvc.perform(get("/api/books/1")).andExpect(jsonPath("$.availableCopies").value(3));
        mvc.perform(post("/api/loans/1/return")).andExpect(status().isOk())
                .andExpect(jsonPath("$.returnedAt").value(LocalDate.now().toString()));
        mvc.perform(get("/api/books/1")).andExpect(jsonPath("$.availableCopies").value(4));
        mvc.perform(post("/api/loans/1/return")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));
    }

    // ---- 4.2.1 Gia hạn ----
    @Test
    void giaHan_cong7NgayTangRenewCount_lanThu3BiChan() throws Exception {
        LocalDate due = loanRepository.findById(1L).orElseThrow().getDueDate();
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.dueDate").value(due.plusDays(7).toString()))
                .andExpect(jsonPath("$.renewCount").value(1));
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(due.plusDays(14).toString()))
                .andExpect(jsonPath("$.renewCount").value(2));
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("RENEW_LIMIT"));
    }

    @Test
    void giaHan_hanTraDungHomNayVanDuocGiaHan() throws Exception {
        Loan loan = loanRepository.findById(1L).orElseThrow();
        loan.setDueDate(LocalDate.now());
        loanRepository.flush();
        mvc.perform(post("/api/loans/1/renew"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dueDate").value(LocalDate.now().plusDays(7).toString()));
    }

    @Test
    void giaHan_cacMaLoi() throws Exception {
        mvc.perform(post("/api/loans/99999/renew"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("NOT_FOUND"));
        mvc.perform(post("/api/loans/3/renew"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("ALREADY_RETURNED"));
        mvc.perform(post("/api/loans/2/renew"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("OVERDUE"));
    }

    // ---- 4.2.2 Lượt mượn của bạn đọc ----
    @Test
    void luotMuon_sapTheoDueDate_dungStatusVaPhiTre() throws Exception {
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(2))
                .andExpect(jsonPath("$[0].bookTitle").value("Sherlock Holmes Toàn Tập"))
                .andExpect(jsonPath("$[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$[0].overdueDays").value(6))
                .andExpect(jsonPath("$[0].lateFee").value(30000))
                .andExpect(jsonPath("$[1].id").value(1))
                .andExpect(jsonPath("$[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$[1].overdueDays").value(0))
                .andExpect(jsonPath("$[1].lateFee").value(0));
    }

    @Test
    void luotMuon_traMuonTinhPhi_locStatus_statusLa_vaBanDocMoi() throws Exception {
        mvc.perform(get("/api/readers/binh.tran@example.com/loans").param("status", "RETURNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(3))
                .andExpect(jsonPath("$[0].overdueDays").value(4))
                .andExpect(jsonPath("$[0].lateFee").value(20000));
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "OVERDUE"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(2));
        mvc.perform(get("/api/readers/an.nguyen@example.com/loans").param("status", "LOST"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"));
        mvc.perform(get("/api/readers/nobody@example.com/loans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }
}
