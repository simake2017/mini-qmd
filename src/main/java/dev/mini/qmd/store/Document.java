package dev.mini.qmd.store;

/**
 * 文档记录 — 文件系统的文件在数据库中的映射。
 * <p>
 * 内容寻址：body 存 content 表（SHA-256 主键），documents 表只存 hash 引用。
 * 同内容不同路径 → 两个 document 指向同一个 content hash。
 *
 * @param id           自增主键
 * @param collection   所属集合名
 * @param path         集合内相对路径
 * @param title        文档标题（从 markdown H1 或文件名提取）
 * @param hash         内容 SHA-256（→ content 表）
 * @param body         文档全文（来自 content 表 JOIN）
 * @param active       是否活跃（0 = 已删除/移出集合）
 * @param modifiedAt   最后修改时间（ISO 8601）
 * @see <a href="qmd:src/store.ts:987-998">QMD documents table</a>
 */
public record Document(
        long id,
        String collection,
        String path,
        String title,
        String hash,
        String body,
        boolean active,
        String modifiedAt
) {
    /**
     * 生成 docid（内容 hash 前 6 位，短且唯一性足够）。
     * <p>
     * 用于搜索结果展示和 {@code qmd get #abc123} 快捷检索。
     */
    public String docid() {
        return hash.substring(0, Math.min(6, hash.length()));
    }

    /**
     * 虚拟路径（qmd://collection/path）。
     */
    public String virtualPath() {
        return "qmd://" + collection + "/" + path;
    }

    /**
     * 显示路径（collection/path，不含 qmd:// 前缀）。
     */
    public String displayPath() {
        return collection + "/" + path;
    }
}
