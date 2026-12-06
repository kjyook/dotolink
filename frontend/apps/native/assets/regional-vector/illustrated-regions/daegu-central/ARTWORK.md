# 대구 교동·동성로·중구 삼덕동 원화 후보

공개 좌표 도안과 기존 C안 재질을 사용한 실제 그림 원화 후보입니다. runtime.json의 available은 제작 후보가 준비됐다는 뜻입니다. 실제 CDN 게시·실기기 설치·사용자 화질 수용은 아직 완료하지 않았습니다.

- 원화와 타일은 Git/앱 밖에 둡니다. 작은 등록·라이선스·provenance만 보관합니다.
- 같은 완성 원화에서 base14–19, 512px XYZ를 추출했습니다. Revision `ec964eb022f667ef0f03c9cf333bb41b1a6500b03d991b1d1d8a6e23008d16bb`.
- 전체 encoded XYZ와 TileJSON은 323,757,371 bytes / 2,877 objects입니다. 앱에 추가되는 새 원화 bytes는 0입니다.
- 원본·좌표 도안·prompt·물체/경계 보정·완성 master·사용한 임시 제작 도구는 별도 외부 source tar.gz에 실제 보관하고 모든 member를 읽어 해시를 확인했습니다. CDN 전달 ZIP과 별개입니다.
- OSM 원본과 공개 modeled building supplement의 좌표를 사용합니다. 공개 데이터의 최신 실측 정확성 또는 모든 생성 pixels의 측량 정확성을 주장하지 않습니다.
- Signed local iPhone은 source closure 뒤 승인된 실행으로 같은 provisional bytes를 LAN에서 표시합니다. 사용자 OK한 revision만 최종 배포 ZIP으로 전달합니다.
