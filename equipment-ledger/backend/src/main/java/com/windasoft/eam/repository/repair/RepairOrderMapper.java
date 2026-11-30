package com.windasoft.eam.repository.repair;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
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
  /**
   * 同一授权范围内按报修时间、ID稳定排序。已解决取completed_at，不取验收时间；
   * 打回未重解决的旧completed_at不生效。相邻报修中前单未解决或时间重叠不构成运行间隔，
   * 不跳过这些工单另找更早记录；范围外工单不参与配对。
   */
  @Select("""
      WITH scoped AS (
        SELECT id, reported_at,
          CASE WHEN status IN (#{pendingAcceptance}, #{completed})
            AND completed_at >= reported_at THEN completed_at END AS resolved_at
        FROM eam_repair_order
        ${ew.customSqlSegment}
      ), sequenced AS (
        SELECT reported_at, resolved_at,
          LAG(resolved_at) OVER (ORDER BY reported_at, id) AS previous_resolved
        FROM scoped
      )
      SELECT COALESCE(SUM(TIMESTAMPDIFF(SECOND, reported_at, resolved_at)), 0) AS repairSeconds,
        COUNT(resolved_at) AS repairSamples,
        COALESCE(SUM(CASE WHEN reported_at >= previous_resolved
          THEN TIMESTAMPDIFF(SECOND, previous_resolved, reported_at) END), 0) AS intervalSeconds,
        COUNT(CASE WHEN reported_at >= previous_resolved THEN 1 END) AS intervalSamples
      FROM sequenced
      """)
  RepairQueryRepository.ReliabilityTotals selectEquipmentReliability(
      @Param(Constants.WRAPPER) QueryWrapper<RepairOrder> query,
      @Param("pendingAcceptance") String pendingAcceptance, @Param("completed") String completed);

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
