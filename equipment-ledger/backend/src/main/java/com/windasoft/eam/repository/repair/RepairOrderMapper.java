package com.windasoft.eam.repository.repair;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Constants;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.windasoft.eam.dto.repair.RepairListRow;
import com.windasoft.eam.entity.repair.RepairOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RepairOrderMapper extends BaseMapper<RepairOrder> {
  /** 分页过滤仍使用 Repository 的授权条件，候选人用 EXISTS 判断，避免关联产生重复行。 */
  @Select("""
      SELECT eam_repair_order.*,
             CASE WHEN eam_repair_order.status = #{waitingStatus} AND EXISTS (
               SELECT 1 FROM eam_repair_candidate c
               WHERE c.tenant_id = eam_repair_order.tenant_id
                 AND c.order_id = eam_repair_order.id
                 AND c.user_id = #{userId}
                 AND c.status = #{candidateStatus}
             ) THEN TRUE ELSE FALSE END AS can_claim
      FROM eam_repair_order
      ${ew.customSqlSegment}
      """)
  Page<RepairListRow> selectListPage(
      Page<RepairListRow> page,
      @Param(Constants.WRAPPER) LambdaQueryWrapper<RepairOrder> query,
      @Param("userId") long userId,
      @Param("waitingStatus") String waitingStatus,
      @Param("candidateStatus") String candidateStatus);
}
