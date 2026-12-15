# The Python loaders, which load the data into the voters database, run by the voters-loader Job on the kind cluster,
# see deploy/kind/voters-loader.yaml. The image has no data, the Job mounts the data folder at /data and
# bin/kind-load-data.sh loads a subset of it, see bin/make-data-subset.sh. Built from the repository root by
# bin/build-images.sh, and by CD:
#   docker build -f db/loader.Dockerfile -t voters-loader .
FROM python:3.12-slim
RUN apt-get update && apt-get install -y --no-install-recommends postgresql-client && rm -rf /var/lib/apt/lists/*
COPY db/requirements.txt /opt/voters/db/requirements.txt
RUN pip install --no-cache-dir -r /opt/voters/db/requirements.txt
COPY bin/load-data.sh bin/kind-load-data.sh bin/make-data-subset.sh bin/upgrade-db.sh bin/load-elections.sh /opt/voters/bin/
# The SQL, so bin/upgrade-db.sh can add tables to a database that's already loaded
COPY db/*.py db/*.sql db/*.txt /opt/voters/db/
RUN useradd --uid 10001 --no-create-home --shell /usr/sbin/nologin voters
USER 10001
ENTRYPOINT ["/opt/voters/bin/kind-load-data.sh"]
