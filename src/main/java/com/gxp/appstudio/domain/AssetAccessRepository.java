package com.gxp.appstudio.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssetAccessRepository extends JpaRepository<AssetAccess, Long> {

    List<AssetAccess> findByEmployeeIdAndAssetCodeAndStatus(String employeeId, String assetCode, String status);

    List<AssetAccess> findByStatus(String status);
}
