package vn.rikkei.libra.ai;

import java.util.List;

public record RecommendationResponse(String query, List<Item> items, String model) {

    /** title, author lấy từ CSDL; reason lấy từ mô hình. */
    public record Item(Long bookId, String title, String author, String reason) {
    }
}
