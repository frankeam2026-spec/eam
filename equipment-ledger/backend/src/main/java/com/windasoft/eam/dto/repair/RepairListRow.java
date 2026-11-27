package com.windasoft.eam.dto.repair;

import com.windasoft.eam.entity.repair.RepairOrder;
import lombok.Getter;
import lombok.Setter;

/** 列表查询的中间投影，复用工单字段映射，只额外携带当前用户的接单资格。 */
@Getter
@Setter
public final class RepairListRow extends RepairOrder {
  private boolean canClaim;
}
