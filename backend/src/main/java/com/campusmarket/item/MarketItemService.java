package com.campusmarket.item;

import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MarketItemService {
    /*
     * 【优化-01 · 已落地】状态字面量收敛成 ItemStatus 枚举。
     *
     * 以前 "DRAFT" / "ON_SALE" / "OFF_SHELF"... 散在 8 个类几十处，拼错一个字母编译器不报错，
     * 只会在运行时变成"状态机莫名卡住"。现在：
     *   - 判断：ItemStatus.ON_SALE.matches(status)（拼错就是编译错误）
     *   - 集合：ItemStatus.names(...) 生成 Set<String>
     *   - 落库：ItemStatus.ON_SALE.db()
     * 数据库列仍是 VARCHAR(16)，所以 Mapper 的 SQL 里还是字符串字面量 ——
     * 那是 SQL 的事，改不动也不该改（TypeHandler 方案会让 Mapper 变复杂，收益不大）。
     * 新增状态时记得同步 sql/01_create_schema.sql 的 ck_items_status。
     */
    private static final Set<String> EDITABLE = ItemStatus.names(
            ItemStatus.DRAFT, ItemStatus.REJECTED, ItemStatus.OFF_SHELF, ItemStatus.UNSOLD, ItemStatus.ON_SALE);

    static final Set<String> CATEGORIES = Set.of("BOOKS", "DORM", "ELECTRONICS", "SPORTS", "OTHER");

    /*
     * 【需求-05 · 已落地】校区从自由文本改成枚举校验。
     *
     * 问题是"一个字段的建模决定三个地方要不要改"：后端校验（这里）、前端下拉（market.js + SellerView）、
     * 数据库约束（ck_items_campus，见 sql/01_create_schema.sql 的 items 建表段）。
     * 现在用户手打"东校"会被 400 拒掉，按校区筛选不会再出现"同一个校区三个值互相看不见"。
     * 想加校区就在这一行加，同时改前端 market.js 的 campuses。
     */
    static final Set<String> CAMPUSES = Set.of("东校区", "西校区", "南校区", "北校区");

    private static final Set<String> CONDITIONS = Set.of("NEW", "LIKE_NEW", "GOOD", "FAIR");

    private final MarketItemMapper items;
    private final ItemLimits limits;

    public MarketItemService(MarketItemMapper items, ItemLimits limits) {
        this.items = items;
        this.limits = limits;
    }

    @Transactional
    public long create(long seller, ItemSubmission input) {
        normalize(input);
        validate(input);
        /*
         * 【优化-02 · 已落地】不再 LAST_INSERT_ID() 回查一次。
         * MarketItemMapper.insert 上有 @Options(useGeneratedKeys = true, keyProperty = "input.id")，
         * 自增主键由 MyBatis 直接回填到 ItemSubmission.id，
         * 于是"insert 和 select 必须同一条连接"这个隐含依赖就消失了。
         * 原来那个 lastInsertId() 方法已经删除，别再引回来。
         */
        items.insert(seller, input);
        long id = input.getId();
        if (isAuction(input.getSaleType())) {
            items.createAuction(id, input);
        }
        return id;
    }

    @Transactional
    public void revise(long seller, long id, ItemSubmission input) {
        normalize(input);
        validate(input);
        MarketItemMapper.LockedItem item = lockOwned(seller, id);
        requireState(EDITABLE.contains(item.getStatus()), "当前状态不支持修改。");
        items.closeAuction(id);
        items.revise(id, input);
        if (isAuction(input.getSaleType())) {
            items.createAuction(id, input);
        }
    }

    @Transactional
    public void submit(long seller, long id) {
        MarketItemMapper.LockedItem item = lockOwned(seller, id);
        requireState(ItemStatus.DRAFT.matches(item.getStatus()), "请先保存为草稿再提交。");
        items.submit(id);
    }

    @Transactional
    public void withdraw(long seller, long id) {
        MarketItemMapper.LockedItem item = lockOwned(seller, id);
        requireState(ItemStatus.names(ItemStatus.PENDING_REVIEW, ItemStatus.ON_SALE, ItemStatus.AUCTIONING)
                .contains(item.getStatus()), "当前状态不支持下架。");
        requireState(!isAuction(item.getSaleType()) || !items.hasBids(id), "已有有效出价，不能下架。");
        items.closeAuction(id);
        items.setStatus(id, ItemStatus.OFF_SHELF.db());
    }

    @Transactional
    public void deleteDraft(long seller, long id) {
        requireState(ItemStatus.DRAFT.matches(lockOwned(seller, id).getStatus()), "只有草稿可以删除。");
        items.closeAuction(id);
        items.setStatus(id, ItemStatus.DELETED.db());
    }

    @Transactional
    public void review(long reviewer, long id, long version, boolean approved, String reason) {
        MarketItemMapper.LockedItem item = items.lock(id);
        if (item == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在。");
        }
        /*
         * 【BUG-03 · 已修复】审核人不能审自己的商品。
         *
         * 以前只校验"状态是 PENDING_REVIEW + version 对得上"，靠"卖家通常没有 ADMIN 角色"隐式保证。
         * 只要给某个卖家授了 ADMIN，他就能自己审自己 —— item_reviews 里会出现
         * reviewer_id == items.seller_id 的记录，答辩时老师一点开就看出来了。
         *
         * 位置有讲究：放在锁之后、if (!approved) 之前，这样"驳回自己"也会被拦。
         * 注意这是业务规则，所以放 Service：任何入口（后台页面、脚本、将来加的批量审核）都得遵守。
         */
        requireState(item.getSellerId() != reviewer, "不能审核自己发布的商品。");
        requireState(ItemStatus.PENDING_REVIEW.matches(item.getStatus()) && item.getVersion() == version,
                "该商品版本已变更，请刷新审核列表。");
        if (!approved) {
            requireText(reason, limits.getReasonMax(), "请填写驳回原因，最多 " + limits.getReasonMax() + " 字。");
            items.recordReview(id, item.getVersion(), reviewer, "REJECTED", reason.strip());
            items.setStatus(id, ItemStatus.REJECTED.db());
            return;
        }

        items.recordReview(id, item.getVersion(), reviewer, "APPROVED", null);
        boolean auction = isAuction(item.getSaleType());
        if (auction && items.openAuction(id) != 1) {
            throw new IllegalStateException("Auction draft is missing");
        }
        items.publish(id, auction ? ItemStatus.AUCTIONING.db() : ItemStatus.ON_SALE.db());
    }

    public MarketItem publicItem(long id) {
        MarketItem item = items.publicItem(id);
        if (item == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在或尚未公开。");
        }
        return item;
    }

    MarketItemMapper.LockedItem lockOwned(long seller, long id) {
        MarketItemMapper.LockedItem item = items.lock(id);
        if (item == null || item.getSellerId() != seller || ItemStatus.DELETED.matches(item.getStatus())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "商品不存在。");
        }
        return item;
    }

    /**
     * 【BUG-04 · 已修复】在最外层统一 strip 一次，再往里传。
     *
     * 原来 title / description / campus 原样入库（对比 ChatController 用的是 getBody().strip()）。
     * 后果：库里存着首尾空格，集市卡片高度突然变高，按 campus 分组出现 "东校区" 和 "东校区 "
     * 两个"幽灵校区"，校区枚举校验也会因为多一个空格而误判。
     *
     * 三个实现细节：
     *   1) 只做一次：Mapper 里不再加 TRIM()，否则规则有两份实现、两处维护；
     *   2) 改的是入参对象本身：ItemSubmission 是可变对象（@Data），set 回去之后
     *      Mapper 读到的就是规范化后的值，不用再传一版数据；
     *   3) 用 String.strip()（按 Unicode 空白判断），不是 trim()（只认 <= U+0020）。
     */
    private void normalize(ItemSubmission input) {
        input.setTitle(strip(input.getTitle()));
        input.setDescription(strip(input.getDescription()));
        input.setCampus(strip(input.getCampus()));
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }

    private void validate(ItemSubmission input) {
        requireText(input.getTitle(), limits.getTitleMax(), "请输入商品标题，最多 " + limits.getTitleMax() + " 字。");
        requireText(input.getDescription(), limits.getDescriptionMax(),
                "请输入商品描述，最多 " + limits.getDescriptionMax() + " 字。");
        if (input.getCampus() == null || !CAMPUSES.contains(input.getCampus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择有效的校区。");
        }
        if (input.getCategory() == null || !CATEGORIES.contains(input.getCategory())
                || input.getConditionCode() == null || !CONDITIONS.contains(input.getConditionCode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择商品分类和成色。");
        }
        if (isAuction(input.getSaleType())) {
            if (!limits.validPrice(input.getStartPrice()) || !limits.validPrice(input.getBidIncrement())
                    || input.getPrice() != null || input.getDurationMinutes() == null
                    || input.getDurationMinutes() < 1 || input.getDurationMinutes() > limits.getDurationMinutesMax()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "请填写起拍价、加价幅度和 1 至 " + limits.getDurationMinutesMax() + " 分钟的时长。");
            }
        } else if (!"FIXED_PRICE".equals(input.getSaleType()) || !limits.validPrice(input.getPrice())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择出售方式并填写有效价格。");
        }
    }

    /*
     * 【优化-07 · 已落地（部分）】字段格式校验交给了 Bean Validation。
     *
     * ItemSubmission 上加了 @NotBlank / @Size，Controller 参数加了 @Valid，
     * MethodArgumentNotValidException 由 ApiExceptionHandler 转成 Result.fail(400, 第一条 message)。
     *
     * 但请注意**长度上限仍然留在这里**：@Size(max = 100) 的 100 必须是编译期常量，
     * 而我们的上限现在来自 app.item.title-max（优化-06）。两者冲突时，
     * 选择"可配置"而不是"声明式"—— 所以注解只负责"非空"，长度和业务规则留在 Service。
     * 分界线始终是：字段自身 → 注解；字段之间 / 状态机 / 权限 → Service。
     */
    public static void requireState(boolean valid, String message) {
        if (!valid) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, message);
        }
    }

    public static void requireText(String value, int limit, String message) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > limit) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
    }

    private boolean isAuction(String saleType) {
        return "AUCTION".equals(saleType);
    }
}
