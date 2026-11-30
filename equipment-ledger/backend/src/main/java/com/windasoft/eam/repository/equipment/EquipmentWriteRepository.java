package com.windasoft.eam.repository.equipment;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.windasoft.eam.entity.equipment.Equipment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 设备台账写仓储：负责设备主体的持久化及版本更新，业务校验在上层完成。 */
@Repository
public class EquipmentWriteRepository {
  private final EquipmentMapper equipment;
  private final EquipmentMediaRepository media;
  private final JdbcTemplate db;

  public EquipmentWriteRepository(
      EquipmentMapper equipment, EquipmentMediaRepository media, JdbcTemplate db) {
    this.equipment = equipment;
    this.media = media;
    this.db = db;
  }

  public int insert(Equipment e) {
    return equipment.insert(e);
  }

  public int insertImported(Equipment e) {
    return equipment.insert(e);
  }

  public int update(Equipment e) {
    return equipment.updateById(e);
  }

  /** 仅修改报修或验收指定的健康状态，并以租户和版本条件防止覆盖并发台账编辑。 */
  public int updateRepairStatus(long tenant, Long id, int version, String status, long user) {
    return equipment.update(null,
        new LambdaUpdateWrapper<Equipment>()
            .eq(Equipment::getTenantId, tenant)
            .eq(Equipment::getId, id)
            .eq(Equipment::getDeleted, 0)
            .eq(Equipment::getRowVersion, version)
            .set(Equipment::getEquipmentStatus, status)
            .set(Equipment::getRowVersion, version + 1)
            .set(Equipment::getUpdatedBy, user));
  }

  public int delete(Long id) {
    return equipment.deleteById(id);
  }

  /** 使用版本条件进行受控更新，防止并发修改直接覆盖已有结果。 */
  public int advanceVersion(long tenant, Long id, int version, long user) {
    return db.update(
        "UPDATE eam_equipment SET row_version=row_version+1, updated_by=?"
            + " WHERE tenant_id=? AND id=? AND deleted=0 AND row_version=?",
        user,
        tenant,
        id,
        version);
  }

  public Equipment find(long tenant, Long id) {
    return media.hydrate(
        equipment.selectOne(
            new LambdaQueryWrapper<Equipment>()
                .eq(Equipment::getTenantId, tenant)
                .eq(Equipment::getId, id)));
  }

  public long countCode(long tenant, String code, Long currentId) {
    var q =
        new LambdaQueryWrapper<Equipment>()
            .eq(Equipment::getTenantId, tenant)
            .eq(Equipment::getEquipmentCode, code);
    if (currentId != null) {
      q.ne(Equipment::getId, currentId);
    }
    return equipment.selectCount(q);
  }

  public long maxEquipmentNumber(String year) {
    String prefix = "EQ-" + year + "-";
    // 编号计数器由当前数据库共享，推进时需计入历史设备编号。
    Long maximum =
        db.queryForObject(
            "SELECT COALESCE(MAX(CAST(SUBSTRING(equipment_code, ?) AS UNSIGNED)),0)"
                + " FROM eam_equipment WHERE equipment_code LIKE ? AND equipment_code REGEXP ?",
            Long.class,
            prefix.length() + 1,
            prefix + "%",
            "^" + prefix + "[0-9]+$");
    return maximum == null ? 0L : maximum;
  }

}
